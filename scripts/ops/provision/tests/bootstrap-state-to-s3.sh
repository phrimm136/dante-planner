#!/usr/bin/env bash
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(git -C "$here" rev-parse --show-toplevel)
script="$here/../bootstrap-state-to-s3.sh"
runner="$repo/scripts/ops/terraform-run.sh"

command -v terraform >/dev/null || {
  echo "bootstrap-state-to-s3 tests: no terraform binary on PATH" >&2
  exit 1
}

work=$(mktemp -d "${TMPDIR:-/tmp}/bootstrap-state-test.XXXXXX")
trap 'rm -rf "$work"' EXIT
export XDG_STATE_HOME="$work/xdg"
export TF_IN_AUTOMATION=1

# shellcheck source-path=SCRIPTDIR source=../bootstrap-state-to-s3.sh
source "$script"
set +e

passed=0
pass() {
  echo "PASS $1"
  passed=$((passed + 1))
}
fail() {
  echo "FAIL $1: $2"
  [ -n "${out:-}" ] && printf '%s\n' "$out" | sed 's/^/    /'
  exit 1
}

tfw() { TF_WORKSPACE=default "$runner" "$@"; }

write_config() {
  mkdir -p "$1"
  cat >"$1/main.tf" <<'EOF'
variable "v" {
  type    = string
  default = "a"
}

resource "terraform_data" "x" {
  count = 2
  input = var.v
}

resource "terraform_data" "y" {
  input = "fixed"
}
EOF
}

add_local_backend() {
  printf 'terraform {\n  backend "local" {}\n}\n' >"$1/backend.tf"
}

track() {
  git -C "$1" init -q && git -C "$1" add -- '*.tf'
}

target() {
  write_config "$1"
  add_local_backend "$1"
  track "$1"
}

tfvars() {
  printf 'v = "%s"\n' "$1" >"$work/$1.tfvars"
}

apply_in() {
  local dir=$1 v
  shift
  for v in "$@"; do
    "$runner" -chdir="$dir" apply -auto-approve -input=false -no-color -var "v=$v" >/dev/null || return 1
  done
}

producer() {
  write_config "$1"
  "$runner" -chdir="$1" init -input=false -no-color >/dev/null || return 1
  shift
  apply_in "$@"
}

# The state a first apply leaves in a stack directory: terraform.tfstate and, after a second
# write, its terraform.tfstate.backup sibling.
place() {
  command cp -f "$1/terraform.tfstate" "$2/terraform.tfstate"
  if [ -e "$1/terraform.tfstate.backup" ]; then
    command cp -f "$1/terraform.tfstate.backup" "$2/terraform.tfstate.backup"
  fi
}

remote_count() { tfw -chdir="$1" state list 2>/dev/null | awk 'NF' | wc -l | tr -d ' '; }
remote_lineage() { tfw -chdir="$1" state pull 2>/dev/null | python3 -c 'import json,sys; print(json.load(sys.stdin)["lineage"])'; }
mode_of() { python3 -c 'import os,stat,sys; print(oct(stat.S_IMODE(os.stat(sys.argv[1]).st_mode))[2:])' "$1"; }

bk="$XDG_STATE_HOME/danteplanner/tf-state-backup"
for value in a b c other left; do tfvars "$value"; done

# Scenario: both bootstrap stacks declare the S3 backend
out=$(python3 - "$repo" <<'EOF'
import re, sys
repo = sys.argv[1]
def block(path):
    text = open(path).read()
    m = re.search(r'backend "s3" \{.*?\n\s*\}', text, re.S)
    return m.group(0) if m else None
ref = block(f"{repo}/terraform/rds/main.tf")
for stack in ("state-backend", "iam-bootstrap"):
    got = block(f"{repo}/terraform/{stack}/versions.tf")
    want = ref.replace('"rds/terraform.tfstate"', f'"{stack}/terraform.tfstate"')
    if got != want:
        print(f"{stack}: backend block differs from terraform/rds's\n{got}")
        sys.exit(1)
EOF
) || fail "both bootstrap stacks declare the S3 backend" "block mismatch"
pass "both bootstrap stacks declare the S3 backend"

# Scenario: the default file is moved aside, pushed and verified
name="the default file is moved aside, pushed and verified"
pa="$work/producer-a"
producer "$pa" "$pa" x a || fail "$name" "setup apply"
s1="$work/s1"
target "$s1"
place "$pa" "$s1"
out=$( (push_state "$s1" acct-s1 remote-s1 "$work/a.tfvars" -backend-config=path="$work/s1.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "exit $rc"
printf '%s\n' "$out" | grep -qx 'verified: state-backend remote-s1 3 resources, the bucket holds the backup'"'"'s state' ||
  fail "$name" "no verified line"
[ ! -e "$s1/terraform.tfstate" ] || fail "$name" "the default file is still in the stack directory"
[ "$(remote_count "$s1")" = 3 ] || fail "$name" "remote holds $(remote_count "$s1") resources"
[ "$(mode_of "$bk/state-backend.acct-s1.tfstate")" = 600 ] || fail "$name" "backup is not mode 600"
[ "$(mode_of "$bk")" = 700 ] || fail "$name" "backup dir is not mode 700"
pass "$name"

# Scenario: a rerun after the push resumes from the backup at verification
name="a rerun after the push resumes from the backup at verification"
before=$(remote_lineage "$s1")
out=$( (push_state "$s1" acct-s1 remote-s1 "$work/a.tfvars" -backend-config=path="$work/s1.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "exit $rc"
printf '%s\n' "$out" | grep -q "^backup: $s1/terraform.tfstate was moved aside by an earlier run; resuming from " ||
  fail "$name" "does not say it resumes from the backup"
printf '%s\n' "$out" | grep -qx 'push: already done; state-backend/terraform.tfstate in remote-s1 holds the backup'"'"'s resources and outputs (the bucket'"'"'s lineage and serial are not compared)' ||
  fail "$name" "does not say the push was already done"
printf '%s\n' "$out" | grep -qx 'count: remote 3, file 3' || fail "$name" "no count line"
printf '%s\n' "$out" | grep -qx 'verified: state-backend remote-s1 3 resources, the bucket holds the backup'"'"'s state' ||
  fail "$name" "no verified line"
pass "$name"

# Scenario: a second state does not overwrite the bucket
name="a second state does not overwrite the bucket"
p2="$work/producer-2"
producer "$p2" "$p2" b || fail "$name" "setup apply"
s2="$work/s2"
target "$s2"
place "$p2" "$s2"
out=$( (push_state "$s2" acct-s2 remote-s1 "$work/b.tfvars" -backend-config=path="$work/s1.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q 'state-backend/terraform.tfstate in remote-s1 holds 3 resources with other resources or outputs than the backup; nothing pushed.' ||
  fail "$name" "the refusal does not name the remote key and the other content"
printf '%s\n' "$out" | grep -q '^push:' && fail "$name" "it pushed"
[ "$(remote_lineage "$s1")" = "$before" ] || fail "$name" "the remote changed"
pass "$name"

# Scenario: a second account in the same stack directory needs no manual step
name="a second account in the same stack directory needs no manual step"
p7="$work/producer-7"
producer "$p7" "$p7" c || fail "$name" "setup apply"
place "$p7" "$s1"
s1_before=$(file_lineage "$work/s1.remote.tfstate")
out=$( (push_state "$s1" acct-s7 remote-s7 "$work/c.tfvars" -backend-config=path="$work/s7.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "exit $rc"
printf '%s\n' "$out" | grep -qx 'verified: state-backend remote-s7 3 resources, the bucket holds the backup'"'"'s state' ||
  fail "$name" "no verified line"
[ "$(remote_lineage "$s1")" = "$(file_lineage "$bk/state-backend.acct-s7.tfstate")" ] ||
  fail "$name" "the stack directory does not point at the second remote"
[ "$(file_lineage "$work/s1.remote.tfstate")" = "$s1_before" ] || fail "$name" "the first remote changed"
pass "$name"

# Scenario: files of different accounts are refused before the push
name="files of different accounts are refused before the push"
acct="$work/acct"
mkdir -p "$acct"
printf 'bucket = "danteplanner-tfstate-111111111111"\nregion = "us-west-2"\n' >"$acct/backend.one.hcl"
printf 'aws_account_id = "222222222222"\n' >"$acct/two.tfvars"
printf 'aws_account_id="111111111111"   # the account this stack applies into\n' >"$acct/one.tfvars"
printf 'region = "us-west-2"\n' >"$acct/none.tfvars"
printf 'bucket = "danteplanner-tfstate-333333333333"\n' >"$acct/backend.three.hcl"
printf 'aws_account_id = "333333333333"\n' >"$acct/three.tfvars"
p8="$work/producer-8"
producer "$p8" "$p8" "arn:aws:iam::111111111111:role/trusted-admin" || fail "$name" "setup apply"
applied_in_three="$acct/applied-in-333.tfstate"
python3 - "$p8/terraform.tfstate" "$applied_in_three" 333333333333 <<'EOF'
import json, sys
state = json.load(open(sys.argv[1]))
account = sys.argv[3]
state["resources"].append({
    "mode": "data", "type": "aws_caller_identity", "name": "current",
    "provider": 'provider["registry.terraform.io/hashicorp/aws"]',
    "instances": [{"schema_version": 0, "sensitive_attributes": [],
                   "attributes": {"account_id": account, "id": account,
                                  "arn": f"arn:aws:iam::{account}:user/applier", "user_id": "AIDAEXAMPLE"}}]})
json.dump(state, open(sys.argv[2], "w"))
EOF
no_ids() { ! printf '%s\n' "$out" | grep -qE '111111111111|222222222222|333333333333'; }

out=$( (check_accounts "$acct/backend.one.hcl" "$acct/two.tfvars" "$applied_in_three") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "tfvars of another account, exit 0"
printf '%s\n' "$out" | grep -q "$acct/backend.one.hcl and $acct/two.tfvars name different accounts" ||
  fail "$name" "does not name both files"
no_ids || fail "$name" "printed an account id"

out=$( (check_accounts "$acct/backend.one.hcl" "$acct/one.tfvars" "$applied_in_three") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "a state that only names the account in an ARN, exit 0"
printf '%s\n' "$out" | grep -q "$applied_in_three was applied in another account than the one $acct/backend.one.hcl names" ||
  fail "$name" "does not name the state file and the backend file"
no_ids || fail "$name" "printed an account id"

out=$( (check_accounts "$acct/backend.one.hcl" "$acct/one.tfvars" "$p2/terraform.tfstate") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "a state without the caller identity, exit 0"
printf '%s\n' "$out" | grep -q "$p2/terraform.tfstate holds no data.aws_caller_identity.current account_id" ||
  fail "$name" "does not name what the state lacks"

out=$( (check_accounts "$acct/backend.one.hcl" "$acct/none.tfvars" "$applied_in_three") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "tfvars without aws_account_id, exit 0"
printf '%s\n' "$out" | grep -q "$acct/none.tfvars sets no aws_account_id" || fail "$name" "does not name the tfvars file"

out=$( (check_accounts "$acct/backend.three.hcl" "$acct/three.tfvars" "$applied_in_three") 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "the account the state was applied in, exit $rc"
no_ids || fail "$name" "printed an account id"
pass "$name"

name="the script refuses before terraform when there is no local state and no backup"
mkdir -p "$work/stub"
printf '#!/bin/sh\necho "stub terraform reached: $*"\nexit 97\n' >"$work/stub/terraform"
chmod +x "$work/stub/terraform"
[ ! -e "$repo/terraform/state-backend/terraform.tfstate" ] || fail "$name" "setup: the checkout holds a state-backend state"
out=$(PATH="$work/stub:$PATH" bash "$script" "$acct/backend.one.hcl" "$acct/one.tfvars" </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q 'terraform.tfstate is missing or empty, and no earlier run left a backup; nothing done' ||
  fail "$name" "does not say the state is missing"
printf '%s\n' "$out" | grep -q 'stub terraform reached' && fail "$name" "it ran terraform"
no_ids || fail "$name" "printed an account id"
pass "$name"

name="a plan that fails stops before anything is called verified"
p5="$work/producer-5"
producer "$p5" "$p5" x a || fail "$name" "setup apply"
s5="$work/s5"
target "$s5"
place "$p5" "$s5"
out=$( (push_state "$s5" acct-s5 remote-s5 "$work/missing.tfvars" -backend-config=path="$work/s5.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q '^state: .* holds the backup'"'"'s resources and outputs' || fail "$name" "the state comparison did not run first"
printf '%s\n' "$out" | grep -q 'cannot be planned from the bucket. Pushed but not verified' || fail "$name" "does not say pushed but not verified"
printf '%s\n' "$out" | grep -q "plan -var-file=$work/missing.tfvars" || fail "$name" "does not name the plan command"
printf '%s\n' "$out" | grep -q '^verified:' && fail "$name" "printed a verified line"
pass "$name"

name="drift between the code and the account does not stop the move"
p12="$work/producer-12"
producer "$p12" "$p12" a || fail "$name" "setup apply"
s12="$work/s12"
target "$s12"
printf 'variable "v" {\n  type    = string\n  default = "a"\n}\n\nresource "terraform_data" "x" {\n  count            = 2\n  input            = var.v\n  triggers_replace = var.v\n}\n\nresource "terraform_data" "y" {\n  input = "fixed"\n}\n' >"$s12/main.tf"
place "$p12" "$s12"
out=$( (push_state "$s12" acct-s12 remote-s12 "$work/other.tfvars" -backend-config=path="$work/s12.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "exit $rc"
printf '%s\n' "$out" | grep -q '^plan: 2 to add, 0 to change, 2 to destroy; this is a difference between the code and the account that the move did not cause. Read ' ||
  fail "$name" "no drift line"
printf '%s\n' "$out" | grep -q '^WARNING: the plan destroys or replaces 2 resources. Read ' || fail "$name" "no destroy warning"
printf '%s\n' "$out" | grep -qx "verified: state-backend remote-s12 3 resources, the bucket holds the backup's state" ||
  fail "$name" "no verified line"
printf '%s\n' "$out" | grep -q 'fixed' && fail "$name" "printed a resource attribute"
pass "$name"

name="a local file with its backup's lineage and serial but other content is refused, also by the bucket"
p13="$work/producer-13"
producer "$p13" "$p13" a || fail "$name" "setup apply"
command cp -R "$p13" "$work/producer-13b"
apply_in "$p13" left && apply_in "$work/producer-13b" right || fail "$name" "setup diverging applies"
[ "$(state_facts "$p13/terraform.tfstate" | cut -d' ' -f2-)" = "$(state_facts "$work/producer-13b/terraform.tfstate" | cut -d' ' -f2-)" ] ||
  fail "$name" "setup: the copies do not share lineage and serial"
s13="$work/s13"
target "$s13"
place "$p13" "$s13"
out=$( (push_state "$s13" acct-s13 remote-s13 "$work/left.tfvars" -backend-config=path="$work/s13.remote.tfstate") </dev/null 2>&1) ||
  fail "$name" "setup move"
backup_13="$bk/state-backend.acct-s13.tfstate"
command cp -f "$work/producer-13b/terraform.tfstate" "$s13/terraform.tfstate"
out=$( (push_state "$s13" acct-s13 remote-s13 "$work/left.tfvars" -backend-config=path="$work/s13.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "same account, exit 0"
printf '%s\n' "$out" | grep -q "$s13/terraform.tfstate and its backup $backup_13 are two different states at one serial" ||
  fail "$name" "does not refuse at the backup"
printf '%s\n' "$out" | grep -qE '^(backup|init|push):' && fail "$name" "it wrote before refusing"
[ "$(state_digest "$backup_13")" = "$(state_digest "$p13/terraform.tfstate")" ] || fail "$name" "the backup no longer holds copy A"
out=$( (remove_local "$s13") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "--remove-local on copy B, exit 0"
printf '%s\n' "$out" | grep -q "$s13/terraform.tfstate has the verified lineage and serial but other resources or outputs" ||
  fail "$name" "--remove-local does not name the content difference"
printf '%s\n' "$out" | grep -q "Run the move again: bootstrap-state-to-s3.sh <path>/backend.acct-s13.hcl <tfvars file>" ||
  fail "$name" "--remove-local does not name the move command"
[ -s "$s13/terraform.tfstate" ] || fail "$name" "--remove-local deleted copy B"
out=$( (push_state "$s13" acct-s13-b remote-s13 "$work/left.tfvars" -backend-config=path="$work/s13.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "fresh backup, exit 0"
printf '%s\n' "$out" | grep -q 'holds 3 resources with other resources or outputs than the backup; nothing pushed.' ||
  fail "$name" "the bucket check does not name the content difference"
printf '%s\n' "$out" | grep -qE 'left|right' && fail "$name" "printed state content"
printf '%s\n' "$out" | grep -q '^verified:' && fail "$name" "printed a verified line"
pass "$name"

name="a marker in the old lineage-and-serial format is treated as unverified"
p15="$work/producer-15"
producer "$p15" "$p15" x a || fail "$name" "setup apply"
s15="$work/s15"
target "$s15"
place "$p15" "$s15"
out=$( (push_state "$s15" acct-s15 remote-s15 "$work/a.tfvars" -backend-config=path="$work/s15.remote.tfstate") </dev/null 2>&1) ||
  fail "$name" "setup move"
marker_15="$bk/state-backend.acct-s15.tfstate.verified"
[ "$(wc -w <"$marker_15" | tr -d ' ')" = 3 ] || fail "$name" "setup: the verified move wrote no three-field marker"
command cp -f "$marker_15" "$work/marker-15"
read -r m_lineage m_serial _ <"$marker_15"
printf '%s %s\n' "$m_lineage" "$m_serial" >"$marker_15"
out=$( (remove_local "$s15") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q 'was never verified' || fail "$name" "does not call it unverified"
[ -s "$s15/terraform.tfstate.backup" ] || fail "$name" "deleted the .backup sibling"
pass "$name"

name="local removal after a verified move removes the sibling and the marker"
command cp -f "$work/marker-15" "$marker_15"
out=$( (remove_local "$s15") 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "exit $rc"
printf '%s\n' "$out" | grep -qx "already moved: $s15/terraform.tfstate (backup $bk/state-backend.acct-s15.tfstate)" ||
  fail "$name" "does not say the file was already moved"
printf '%s\n' "$out" | grep -qx "removed: $s15/terraform.tfstate.backup" || fail "$name" "does not print the .backup sibling"
printf '%s\n' "$out" | grep -qx "removed: $marker_15" && [ ! -e "$marker_15" ] || fail "$name" "the marker was not removed"
[ ! -e "$s15/terraform.tfstate.backup" ] || fail "$name" "the sibling is left"
pass "$name"

# Scenario: local removal needs a verified move
name="local removal needs a verified move"
[ -s "$bk/state-backend.acct-s5.tfstate" ] && [ ! -e "$bk/state-backend.acct-s5.tfstate.verified" ] ||
  fail "$name" "setup: the failed plan left a marker or no backup"
out=$( (remove_local "$s5") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "before verify, exit 0"
printf '%s\n' "$out" | grep -q "Run the move first: bootstrap-state-to-s3.sh <path>/backend.acct-s5.hcl <tfvars file>" ||
  fail "$name" "does not name the move command"
[ -s "$s5/terraform.tfstate.backup" ] || fail "$name" "removed an unverified sibling"
[ -s "$bk/state-backend.acct-s1.tfstate.verified" ] || fail "$name" "setup: the verified move wrote no marker"
command cp -f "$bk/state-backend.acct-s1.tfstate.verified" "$bk/state-backend.acct-s5.tfstate.verified"
out=$( (remove_local "$s5") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "marker of another state, exit 0"
[ -s "$s5/terraform.tfstate.backup" ] || fail "$name" "removed a sibling whose marker belongs to another state"
pass "$name"

# Scenario: local removal needs the backup
name="local removal needs the backup"
p9="$work/producer-9"
producer "$p9" "$p9" a || fail "$name" "setup apply"
out=$( (remove_local "$p9") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "no backup, exit 0"
printf '%s\n' "$out" | grep -q "no backup of $p9/terraform.tfstate" || fail "$name" "does not say there is no backup"
[ -s "$p9/terraform.tfstate" ] || fail "$name" "removed a file with no backup"
pass "$name"

p11="$work/producer-11"
producer "$p11" "$p11" x || fail "p11 setup" "first apply"
command cp -f "$p11/terraform.tfstate" "$work/p11-older.tfstate"
apply_in "$p11" a || fail "p11 setup" "second apply"
s11="$work/s11"
target "$s11"
place "$p11" "$s11"
out=$( (push_state "$s11" acct-s11 remote-s11 "$work/a.tfvars" -backend-config=path="$work/s11.remote.tfstate") </dev/null 2>&1) ||
  fail "p11 setup" "first move"
s11_backup="$bk/state-backend.acct-s11.tfstate"

name="a local file behind its own backup does not replace it"
command cp -f "$s11_backup" "$work/s11-backup-before"
command cp -f "$work/p11-older.tfstate" "$s11/terraform.tfstate"
out=$( (push_state "$s11" acct-s11 remote-s11 "$work/a.tfvars" -backend-config=path="$work/s11.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "$s11/terraform.tfstate is behind its own backup $s11_backup" || fail "$name" "does not say the file is behind"
printf '%s\n' "$out" | grep -qE '^(backup|init|push):' && fail "$name" "it wrote before refusing"
cmp -s "$s11_backup" "$work/s11-backup-before" || fail "$name" "the backup was replaced"
pass "$name"

name="local removal refuses a local file that moved on at the same count"
apply_in "$p11" other || fail "$name" "setup apply"
command cp -f "$p11/terraform.tfstate" "$s11/terraform.tfstate"
[ "$(file_count "$s11/terraform.tfstate")" = 3 ] || fail "$name" "setup: the count changed"
out=$( (remove_local "$s11") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "$s11/terraform.tfstate is newer than the verified copy" || fail "$name" "does not say the local file is newer"
printf '%s\n' "$out" | grep -q "Run the move again: bootstrap-state-to-s3.sh <path>/backend.acct-s11.hcl" ||
  fail "$name" "does not name the move command"
[ -s "$s11/terraform.tfstate" ] || fail "$name" "removed the newer file"
pass "$name"

name="a failed push prints the script's message and no bucket name"
real_terraform=$(command -v terraform)
mkdir -p "$work/pushfail"
cat >"$work/pushfail/terraform" <<EOF
#!/bin/sh
case " \$* " in
  *" push "*)
    echo "Lock Info: Path: danteplanner-tfstate-999999999999/state-backend/terraform.tfstate"
    echo "Error acquiring the state lock: s3://danteplanner-tfstate-999999999999" >&2
    exit 1 ;;
esac
exec "$real_terraform" "\$@"
EOF
chmod +x "$work/pushfail/terraform"
p10="$work/producer-10"
s10="$work/s10"
producer "$p10" "$p10" a || fail "$name" "setup apply"
target "$s10"
place "$p10" "$s10"
out=$( (PATH="$work/pushfail:$PATH" push_state "$s10" acct-s10 remote-s10 "$work/a.tfvars" \
  -backend-config=path="$work/s10.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q '^push: failed; the remote may be unchanged. Read ' || fail "$name" "no push failure line"
printf '%s\n' "$out" | grep -q '999999999999' && fail "$name" "the bucket name reached the output"
pass "$name"

name="a bucket state that differs from the backup after the push is not verified"
mkdir -p "$work/tamper"
cat >"$work/tamper/terraform" <<EOF
#!/bin/sh
case " \$* " in
  *" push "*)
    "$real_terraform" "\$@"; rc=\$?; touch "$work/tamper/pushed"; exit \$rc ;;
  *" pull "*)
    if [ -e "$work/tamper/pushed" ]; then
      "$real_terraform" "\$@" | python3 -c 'import json, sys; d = json.load(sys.stdin); d["resources"][0]["instances"][0]["attributes"]["input"] = "tampered"; json.dump(d, sys.stdout)'
      exit 0
    fi ;;
esac
exec "$real_terraform" "\$@"
EOF
chmod +x "$work/tamper/terraform"
p14="$work/producer-14"
s14="$work/s14"
producer "$p14" "$p14" a || fail "$name" "setup apply"
target "$s14"
place "$p14" "$s14"
out=$( (PATH="$work/tamper:$PATH" push_state "$s14" acct-s14 remote-s14 "$work/a.tfvars" \
  -backend-config=path="$work/s14.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q '^push: ' || fail "$name" "setup: did not push"
printf '%s\n' "$out" | grep -q 'differs from the backup in content (resources or outputs). Pushed but not verified.' ||
  fail "$name" "does not name the content difference"
printf '%s\n' "$out" | grep -q 'tampered' && fail "$name" "printed state content"
[ ! -e "$bk/state-backend.acct-s14.tfstate.verified" ] || fail "$name" "wrote a marker"
pass "$name"

name="a bucket that stores the push under a new lineage at serial 1 still verifies, resumes and allows removal"
mkdir -p "$work/s3like"
cat >"$work/s3like/terraform" <<EOF
#!/bin/sh
case " \$* " in
  *" pull "*)
    "$real_terraform" "\$@" | python3 -c '
import json, sys
raw = sys.stdin.read()
if raw.strip():
    state = json.loads(raw)
    state["lineage"] = "00000000-0000-4000-8000-000000000000"
    state["serial"] = 1
    json.dump(state, sys.stdout)
'
    exit 0 ;;
esac
exec "$real_terraform" "\$@"
EOF
chmod +x "$work/s3like/terraform"
p16="$work/producer-16"
s16="$work/s16"
producer "$p16" "$p16" x a || fail "$name" "setup apply"
target "$s16"
place "$p16" "$s16"
out=$( (PATH="$work/s3like:$PATH" push_state "$s16" acct-s16 remote-s16 "$work/a.tfvars" \
  -backend-config=path="$work/s16.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "first run, exit $rc"
printf '%s\n' "$out" | grep -q "^state: .*(content only; bucket lineage other, serial 1)$" || fail "$name" "first run: no content-only state line"
printf '%s\n' "$out" | grep -qx "verified: state-backend remote-s16 3 resources, the bucket holds the backup's state" ||
  fail "$name" "first run: no verified line"
out=$( (PATH="$work/s3like:$PATH" push_state "$s16" acct-s16 remote-s16 "$work/a.tfvars" \
  -backend-config=path="$work/s16.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "rerun, exit $rc"
printf '%s\n' "$out" | grep -q '^push: already done' || fail "$name" "the rerun did not resume"
printf '%s\n' "$out" | grep -qx "verified: state-backend remote-s16 3 resources, the bucket holds the backup's state" ||
  fail "$name" "rerun: no verified line"
out=$( (remove_local "$s16") 2>&1)
rc=$?
[ "$rc" -eq 0 ] || fail "$name" "--remove-local, exit $rc"
[ ! -e "$s16/terraform.tfstate" ] && [ ! -e "$s16/terraform.tfstate.backup" ] || fail "$name" "--remove-local left the file or its sibling"
pass "$name"

p17="$work/producer-17"
producer "$p17" "$p17" a || fail "declaration setup" "apply"

name="a state the stack does not declare is refused before backup, init and push"
s17="$work/s17"
mkdir -p "$s17"
printf 'resource "terraform_data" "unrelated" {\n  input = "x"\n}\n' >"$s17/main.tf"
add_local_backend "$s17"
track "$s17"
place "$p17" "$s17"
out=$( (push_state "$s17" acct-s17 remote-s17 "$work/a.tfvars" -backend-config=path="$work/s17.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "holds resources state-backend does not declare, so it is another stack's state or the code dropped a resource: terraform_data.x, terraform_data.y; nothing done." ||
  fail "$name" "does not list the undeclared addresses"
printf '%s\n' "$out" | grep -qE '^(backup|init|push):' && fail "$name" "it wrote before refusing"
[ ! -e "$bk/state-backend.acct-s17.tfstate" ] || fail "$name" "wrote a backup"
[ -s "$s17/terraform.tfstate" ] || fail "$name" "moved the local file"
[ ! -e "$work/s17.remote.tfstate" ] || fail "$name" "the bucket was written"
pass "$name"

name="a state holding a resource the code no longer declares is refused and names it"
s18="$work/s18"
mkdir -p "$s18"
printf 'variable "v" {\n  type    = string\n  default = "a"\n}\n\nresource "terraform_data" "x" {\n  count = 2\n  input = var.v\n}\n' >"$s18/main.tf"
add_local_backend "$s18"
track "$s18"
place "$p17" "$s18"
out=$( (push_state "$s18" acct-s18 remote-s18 "$work/a.tfvars" -backend-config=path="$work/s18.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q 'or the code dropped a resource: terraform_data.y; nothing done.' || fail "$name" "does not name terraform_data.y alone"
[ ! -e "$work/s18.remote.tfstate" ] || fail "$name" "the bucket was written"
pass "$name"

name="a state whose instances the stack declares in another form is refused"
s19="$work/s19"
mkdir -p "$s19"
printf 'resource "terraform_data" "x" {\n  input = "a"\n}\n\nresource "terraform_data" "y" {\n  input = "fixed"\n}\n' >"$s19/main.tf"
add_local_backend "$s19"
track "$s19"
place "$p17" "$s19"
out=$( (push_state "$s19" acct-s19 remote-s19 "$work/a.tfvars" -backend-config=path="$work/s19.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q 'declares in another form (count or for_each against a single instance), so it is another stack'"'"'s state: terraform_data.x; nothing done.' ||
  fail "$name" "does not name terraform_data.x"
[ ! -e "$work/s19.remote.tfstate" ] || fail "$name" "the bucket was written"
pass "$name"

name="the real state-backend stack refuses a state with resources it does not declare"
out=$( (check_declared "$repo/terraform/state-backend" "$applied_in_three") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q 'holds resources state-backend does not declare, so it is another stack'"'"'s state or the code dropped a resource: terraform_data.x, terraform_data.y; nothing done.' ||
  fail "$name" "does not name the undeclared addresses"
pass "$name"

name="the real state-backend stack refuses an iam-bootstrap state as undeclared"
iam_bootstrap_like="$acct/iam-bootstrap-like.tfstate"
python3 - "$applied_in_three" "$iam_bootstrap_like" <<'EOF'
import json, sys
state = json.load(open(sys.argv[1]))
caller = [r for r in state["resources"] if r["type"] == "aws_caller_identity"]
def managed(resource_type, name, index=None):
    instance = {"schema_version": 0, "sensitive_attributes": [], "attributes": {"id": "fixture"}}
    if index is not None:
        instance["index_key"] = index
    return {"mode": "managed", "type": resource_type, "name": name,
            "provider": 'provider["registry.terraform.io/hashicorp/aws"]', "instances": [instance]}
state["resources"] = caller + [
    managed("aws_iam_openid_connect_provider", "github", 0),
    managed("aws_iam_policy", "deploy_surge"), managed("aws_iam_policy", "provisioning"),
    managed("aws_iam_role", "provisioner"),
    managed("aws_iam_role_policy_attachment", "deploy_surge"),
    managed("aws_iam_role_policy_attachment", "provisioning")]
json.dump(state, open(sys.argv[2], "w"))
EOF
out=$( (check_declared "$repo/terraform/state-backend" "$iam_bootstrap_like") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "holds resources state-backend does not declare, so it is another stack's state or the code dropped a resource: aws_iam_openid_connect_provider.github, aws_iam_policy.deploy_surge, aws_iam_policy.provisioning, aws_iam_role.provisioner, aws_iam_role_policy_attachment.deploy_surge, aws_iam_role_policy_attachment.provisioning; nothing done." ||
  fail "$name" "does not name the six identity addresses"
pass "$name"

# Every remaining refusal, one scenario each.

stub_terraform() {
  local dir=$1 body=$2
  mkdir -p "$dir"
  cat >"$dir/terraform" <<EOF
#!/bin/sh
$body
exec "$real_terraform" "\$@"
EOF
  chmod +x "$dir/terraform"
}

refused_before_writes() {
  printf '%s\n' "$out" | grep -qE '^(backup|init|push):' && fail "$1" "it wrote before refusing"
  return 0
}

name="a stack directory outside git is refused before any write"
s20="$work/s20"
write_config "$s20"
add_local_backend "$s20"
place "$p2" "$s20"
out=$( (push_state "$s20" acct-s20 remote-s20 "$work/b.tfvars" -backend-config=path="$work/s20.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "stack: cannot list the tracked .tf files of $s20; nothing done" || fail "$name" "does not say the files cannot be listed"
refused_before_writes "$name"
[ -s "$s20/terraform.tfstate" ] || fail "$name" "moved the local file"
pass "$name"

name="a missing local file with no backup is refused"
s21="$work/s21"
target "$s21"
out=$( (push_state "$s21" acct-s21 remote-s21 "$work/a.tfvars" -backend-config=path="$work/s21.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -qx "local state file $s21/terraform.tfstate is missing; nothing done" || fail "$name" "does not say the file is missing"
refused_before_writes "$name"
pass "$name"

name="an empty local file is refused"
: >"$s21/terraform.tfstate"
out=$( (push_state "$s21" acct-s21 remote-s21 "$work/a.tfvars" -backend-config=path="$work/s21.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -qx "local state file $s21/terraform.tfstate is empty; nothing done" || fail "$name" "does not say the file is empty"
refused_before_writes "$name"
[ ! -e "$bk/state-backend.acct-s21.tfstate" ] || fail "$name" "wrote a backup"
pass "$name"

name="a backup holding another lineage is not overwritten"
s22="$work/s22"
target "$s22"
place "$p2" "$s22"
backup_22="$bk/state-backend.acct-s22.tfstate"
command cp -f "$pa/terraform.tfstate" "$backup_22"
[ "$(file_lineage "$backup_22")" != "$(file_lineage "$s22/terraform.tfstate")" ] || fail "$name" "setup: the lineages match"
command cp -f "$backup_22" "$work/backup-22-before"
out=$( (push_state "$s22" acct-s22 remote-s22 "$work/b.tfvars" -backend-config=path="$work/s22.remote.tfstate") </dev/null 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "$backup_22 already holds a different state (another lineage); nothing done." || fail "$name" "does not name the other lineage"
refused_before_writes "$name"
cmp -s "$backup_22" "$work/backup-22-before" || fail "$name" "the backup changed"
[ -s "$s22/terraform.tfstate" ] || fail "$name" "moved the local file"
pass "$name"

push_with_stub() {
  local stub=$1 dir=$2 account=$3
  place "$p2" "$dir"
  out=$( (PATH="$stub:$PATH" push_state "$dir" "$account" "remote-$account" "$work/b.tfvars" \
    -backend-config=path="$work/$account.remote.tfstate") </dev/null 2>&1)
}

name="a failed init keeps the backup and says so"
stub_terraform "$work/initfail" 'case " $* " in *" init "*) echo "init stub failed" >&2; exit 1 ;; esac'
s24="$work/s24"
target "$s24"
push_with_stub "$work/initfail" "$s24" acct-s24
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "^init: failed against remote-acct-s24; read .* The backup at $bk/state-backend.acct-s24.tfstate is intact" ||
  fail "$name" "does not say init failed with the backup intact"
[ -s "$bk/state-backend.acct-s24.tfstate" ] || fail "$name" "no backup"
printf '%s\n' "$out" | grep -q '^push:' && fail "$name" "it pushed"
pass "$name"

name="an unreadable bucket before the push stops with nothing pushed"
stub_terraform "$work/pullfail" 'case " $* " in *" pull "*) exit 1 ;; esac'
s25="$work/s25"
target "$s25"
push_with_stub "$work/pullfail" "$s25" acct-s25
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "^remote: could not read state-backend/terraform.tfstate in remote-acct-s25; read .* Nothing pushed; re-run this command." ||
  fail "$name" "does not say the bucket could not be read"
printf '%s\n' "$out" | grep -q '^push:' && fail "$name" "it pushed"
pass "$name"

name="an unlistable bucket after the push is not verified"
stub_terraform "$work/listfail" 'case " $* " in *" list "*) exit 1 ;; esac'
s26="$work/s26"
target "$s26"
push_with_stub "$work/listfail" "$s26" acct-s26
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q "^count: could not list state-backend/terraform.tfstate in remote-acct-s26 after the push; read .* Pushed but not verified; next: " ||
  fail "$name" "does not say the bucket could not be listed"
printf '%s\n' "$out" | grep -q '^verified:' && fail "$name" "printed a verified line"
pass "$name"

name="a bucket listing another resource count after the push is not verified"
stub_terraform "$work/listextra" 'case " $* " in *" list "*) "'"$real_terraform"'" "$@"; echo terraform_data.extra; exit 0 ;; esac'
s27="$work/s27"
target "$s27"
push_with_stub "$work/listextra" "$s27" acct-s27
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -qx "count: state-backend/terraform.tfstate in remote-acct-s27 lists 4 resources but the file holds 3. Pushed but not verified." ||
  fail "$name" "does not name the two counts"
printf '%s\n' "$out" | grep -q '^verified:' && fail "$name" "printed a verified line"
pass "$name"

name="an unreadable bucket after the push is not verified"
stub_terraform "$work/pullfail-after" 'case " $* " in
  *" push "*) "'"$real_terraform"'" "$@"; rc=$?; touch "'"$work"'/pullfail-after/pushed"; exit $rc ;;
  *" pull "*) [ -e "'"$work"'/pullfail-after/pushed" ] && exit 1 ;;
esac'
s28="$work/s28"
target "$s28"
push_with_stub "$work/pullfail-after" "$s28" acct-s28
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -q '^push: ' || fail "$name" "setup: did not push"
printf '%s\n' "$out" | grep -q "^state: could not read state-backend/terraform.tfstate in remote-acct-s28 after the push; read .* Pushed but not verified; re-run this command." ||
  fail "$name" "does not say the bucket could not be read after the push"
printf '%s\n' "$out" | grep -q '^verified:' && fail "$name" "printed a verified line"
pass "$name"

name="local removal with no local file and no sibling has nothing to remove"
s29="$work/s29"
target "$s29"
out=$( (remove_local "$s29") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -qx "nothing to remove: $s29/terraform.tfstate is missing or empty and has no .backup sibling" ||
  fail "$name" "does not say there is nothing to remove"
pass "$name"

name="local removal refuses when two backups match the local file"
p30="$work/producer-30"
producer "$p30" "$p30" a || fail "$name" "setup apply"
s30="$work/s30"
target "$s30"
place "$p30" "$s30"
command cp -f "$p30/terraform.tfstate" "$bk/state-backend.acct-s30a.tfstate"
command cp -f "$p30/terraform.tfstate" "$bk/state-backend.acct-s30b.tfstate"
out=$( (remove_local "$s30") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -qx "more than one backup under $bk matches $s30/terraform.tfstate; nothing removed" ||
  fail "$name" "does not say two backups match"
[ -s "$s30/terraform.tfstate" ] || fail "$name" "removed the local file"
pass "$name"

name="a backend file whose bucket carries no account id is refused"
printf 'bucket = "danteplanner-tfstate"\n' >"$acct/backend.noid.hcl"
out=$( (check_accounts "$acct/backend.noid.hcl" "$acct/one.tfvars" "$applied_in_three") 2>&1)
rc=$?
[ "$rc" -ne 0 ] || fail "$name" "exit 0"
printf '%s\n' "$out" | grep -qx "accounts: the bucket in $acct/backend.noid.hcl does not end in an account id; nothing done" ||
  fail "$name" "does not name the backend file"
pass "$name"

run_main() {
  out=$(PATH="$work/stub:$PATH" bash "$script" "$@" </dev/null 2>&1)
}

name="the script refuses a wrong argument count with its usage"
for args in "" "$acct/backend.one.hcl" "$acct/backend.one.hcl $acct/one.tfvars extra" "--remove-local extra"; do
  # shellcheck disable=SC2086
  run_main $args
  rc=$?
  [ "$rc" -eq 2 ] || fail "$name" "'$args': exit $rc"
  printf '%s\n' "$out" | grep -q '^usage: bootstrap-state-to-s3.sh <backend file> <tfvars file>$' || fail "$name" "'$args': no usage line"
done
pass "$name"

name="the script refuses a missing or misnamed input file before terraform"
run_main "$acct/backend.absent.hcl" "$acct/one.tfvars"
[ $? -ne 0 ] || fail "$name" "missing backend file, exit 0"
printf '%s\n' "$out" | grep -qx "backend file $acct/backend.absent.hcl is missing; copy terraform/backend.account.hcl.example" ||
  fail "$name" "does not name the missing backend file"
command cp -f "$acct/backend.one.hcl" "$acct/one-backend.hcl"
run_main "$acct/one-backend.hcl" "$acct/one.tfvars"
[ $? -ne 0 ] || fail "$name" "misnamed backend file, exit 0"
printf '%s\n' "$out" | grep -qx "backend file must be named backend.<account>.hcl, got one-backend.hcl" ||
  fail "$name" "does not name the expected backend file name"
run_main "$acct/backend.one.hcl" "$acct/absent.tfvars"
[ $? -ne 0 ] || fail "$name" "missing tfvars file, exit 0"
printf '%s\n' "$out" | grep -qx "tfvars file $acct/absent.tfvars is missing" || fail "$name" "does not name the missing tfvars file"
printf '%s\n' "$out" | grep -q 'stub terraform reached' && fail "$name" "it ran terraform"
pass "$name"

echo "bootstrap-state-to-s3 tests: $passed passed"
