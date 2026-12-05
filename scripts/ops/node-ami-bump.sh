#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
PINS="terraform/node-amis.json"
PARAMETER="/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
BRANCH="bot/node-ami"
BASE="main"

pins_file="$REPO_DIR/$PINS"
current=$(jq -c . "$pins_file")
next="$current"
changes=""

for region in $(jq -r 'keys_unsorted[]' <<<"$current"); do
  pinned=$(jq -r --arg r "$region" '.[$r]' <<<"$current")
  latest=$(aws ssm get-parameter --region "$region" --name "$PARAMETER" \
    --query Parameter.Value --output text)
  if ! [[ "$latest" =~ ^ami-[0-9a-f]{8,17}$ ]]; then
    echo "$region: $PARAMETER returned '$latest', which is not an AMI id; nothing changed" >&2
    exit 1
  fi
  if [ "$latest" != "$pinned" ]; then
    next=$(jq -c --arg r "$region" --arg a "$latest" '.[$r] = $a' <<<"$next")
    changes+="- \`$region\`: \`$pinned\` -> \`$latest\`"$'\n'
  fi
done

if [ -z "$changes" ]; then
  echo "node AMIs current: $current"
  exit 0
fi

title="chore(terraform): move the node AMI pins to the newest Amazon Linux 2023"
marker="<!-- node-amis $next -->"
body="The newest AMI behind \`$PARAMETER\` differs from the pin:

${changes}
After merging, plan and apply \`oregon\` and \`seoul\`: the app launch template takes the new image,
and each pet keeps its image until its \`node_generation\` number is raised.

$marker"

declined=$(gh pr list --head "$BRANCH" --base "$BASE" --state closed --json body,mergedAt |
  jq --arg m "$marker" 'any(.[]; .mergedAt == null and (.body | contains($m)))')
if [ "$declined" = true ]; then
  echo "a pull request proposing $next was closed without merging; not proposing it again"
  exit 0
fi

lease=""
proposed=""
if git -C "$REPO_DIR" fetch -q origin "+refs/heads/$BRANCH:refs/remotes/origin/$BRANCH" 2>/dev/null; then
  lease=$(git -C "$REPO_DIR" rev-parse "refs/remotes/origin/$BRANCH")
  proposed=$(git -C "$REPO_DIR" show "$lease:$PINS" 2>/dev/null | jq -c . 2>/dev/null) || proposed=""
fi

pushed=false
if [ "$proposed" != "$next" ]; then
  git -C "$REPO_DIR" switch -q -C "$BRANCH"
  jq . <<<"$next" >"$pins_file"
  git -C "$REPO_DIR" add "$PINS"
  git -C "$REPO_DIR" -c user.name="github-actions[bot]" \
    -c user.email="github-actions[bot]@users.noreply.github.com" commit -q -m "$title"
  git -C "$REPO_DIR" push -q --force-with-lease="refs/heads/$BRANCH:$lease" origin "HEAD:refs/heads/$BRANCH"
  pushed=true
fi

existing=$(gh pr list --head "$BRANCH" --base "$BASE" --state open --json number --jq '.[0].number // empty')
if [ -n "$existing" ] && [ "$pushed" = true ]; then
  gh pr edit "$existing" --title "$title" --body "$body"
  echo "updated pull request #$existing"
elif [ -n "$existing" ]; then
  echo "pull request #$existing already proposes $next"
else
  gh pr create --base "$BASE" --head "$BRANCH" --title "$title" --body "$body"
fi
