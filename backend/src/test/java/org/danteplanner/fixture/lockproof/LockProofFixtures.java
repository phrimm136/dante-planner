package org.danteplanner.fixture.lockproof;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.UserRole;

public final class LockProofFixtures {

    private LockProofFixtures() {
    }

    public static final class ForgedProof {

        HeldAccount forged() {
            return HeldAccount.of(1L, UserRole.NORMAL, null, null);
        }
    }

    public static final class KeptProof {

        private final HeldAccount kept;

        KeptProof(HeldAccount kept) {
            this.kept = kept;
        }

        long userId() {
            return kept.userId();
        }
    }

    @RestController
    public static final class ProofController {

        public long handle(HeldAccount account) {
            return account.userId();
        }
    }

    public static class TransactionalProofReturner {

        @Transactional
        public HeldAccount held(HeldAccount account) {
            return account;
        }
    }
}
