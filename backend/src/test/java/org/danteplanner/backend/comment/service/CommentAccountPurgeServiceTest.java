package org.danteplanner.backend.comment.service;

import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.shared.util.CommentConstants;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.comment.repository.PlannerCommentVoteRepository;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.inOrder;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class CommentAccountPurgeServiceTest {

    private static final Long USER_ID = 123L;
    private static final Long SENTINEL_ID = 0L;

    @Mock private PlannerCommentRepository plannerCommentRepository;
    @Mock private PlannerCommentVoteRepository plannerCommentVoteRepository;

    @InjectMocks private CommentAccountPurgeService purgeService;

    @Test
    void reassignToSentinel_WhenSentinelAlreadyVoted_DeletesCollisionsFirst() {
        PurgeableAccount purged = Proofs.purgeableAccount(USER_ID);

        purgeService.reassignToSentinel(purged, SENTINEL_ID);

        // Reassigning a vote the sentinel already cast on the same comment would duplicate the
        // composite key, so the collision has to be dropped before the reassignment runs.
        var inOrder = inOrder(plannerCommentVoteRepository, plannerCommentRepository);
        inOrder.verify(plannerCommentVoteRepository).deleteVotesCollidingWithSentinel(purged, SENTINEL_ID);
        inOrder.verify(plannerCommentVoteRepository).reassignUserVotes(purged, SENTINEL_ID);
        inOrder.verify(plannerCommentRepository).anonymizeCommentsToSentinel(
                purged, SENTINEL_ID, CommentConstants.DELETED_CONTENT);
    }
}
