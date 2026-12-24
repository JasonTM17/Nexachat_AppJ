package com.nexachat.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.user.service.UserBlockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class FollowFlowIT extends FeatureItSupport {

    @BeforeEach
    public void enableSocial() {
        enableSocialFeatures();
    }

    @Test
    public void followUnfollowUpdatesCountsNotificationsAndFeedFilter() throws Exception {
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        Actor carol = newUser("Carol");

        JsonNode bobPost = json(postAs(bob, "/api/social/v1/posts", Map.of(
                "body", "Bob post", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated()));
        postAs(carol, "/api/social/v1/posts", Map.of(
                "body", "Carol post", "clientPostId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated());

        // Initially not following, friendship NONE
        JsonNode initialProfile = json(getAs(alice, "/api/social/v1/authors/" + bob.id())
                .andExpect(status().isOk()));
        assertThat(initialProfile.get("following").asBoolean()).isFalse();
        assertThat(initialProfile.get("followerCount").asLong()).isZero();
        assertThat(initialProfile.get("friendshipStatus").asText()).isEqualTo("NONE");

        // Self-follow rejected
        putAs(alice, "/api/social/v1/authors/" + alice.id() + "/follow", null)
                .andExpect(status().isBadRequest());

        // Alice follows Bob twice (idempotent, single activity item)
        JsonNode followRes = json(putAs(alice, "/api/social/v1/authors/" + bob.id() + "/follow", null)
                .andExpect(status().isOk()));
        assertThat(followRes.get("following").asBoolean()).isTrue();
        assertThat(followRes.get("followerCount").asLong()).isOne();
        putAs(alice, "/api/social/v1/authors/" + bob.id() + "/follow", null)
                .andExpect(status().isOk());

        JsonNode bobActivity = json(getAs(bob, "/api/v1/activity").andExpect(status().isOk()));
        assertThat(bobActivity.path("unreadCount").asInt()).isOne();
        assertThat(bobActivity.at("/items/0/kind").asText()).isEqualTo("USER_FOLLOWED");
        assertThat(bobActivity.at("/items/0/actorId").asText()).isEqualTo(alice.id().toString());

        // Following feed returns only Bob's post
        JsonNode followingFeed = json(getAs(alice, "/api/social/v1/posts?following=true")
                .andExpect(status().isOk()));
        assertThat(followingFeed.get("items").size()).isOne();
        assertThat(followingFeed.at("/items/0/id").asText()).isEqualTo(bobPost.get("id").asText());

        // Followers / following endpoints reflect the edge
        JsonNode followers = json(getAs(alice, "/api/social/v1/authors/" + bob.id() + "/followers")
                .andExpect(status().isOk()));
        assertThat(followers.get("items").size()).isOne();
        assertThat(followers.at("/items/0/userId").asText()).isEqualTo(alice.id().toString());

        // Send friend request & verify friendshipStatus transitions on AuthorProfile
        postAs(alice, "/api/v1/friends/" + bob.id() + "/request", null).andExpect(status().isNoContent());
        JsonNode outgoingProfile = json(getAs(alice, "/api/social/v1/authors/" + bob.id())
                .andExpect(status().isOk()));
        assertThat(outgoingProfile.get("friendshipStatus").asText()).isEqualTo("OUTGOING_PENDING");
        assertThat(outgoingProfile.get("following").asBoolean()).isTrue();
        assertThat(outgoingProfile.get("followerCount").asLong()).isOne();

        JsonNode incomingProfile = json(getAs(bob, "/api/social/v1/authors/" + alice.id())
                .andExpect(status().isOk()));
        assertThat(incomingProfile.get("friendshipStatus").asText()).isEqualTo("INCOMING_PENDING");
        assertThat(incomingProfile.get("followedBy").asBoolean()).isTrue();

        postAs(bob, "/api/v1/friends/" + alice.id() + "/accept", null).andExpect(status().isNoContent());
        JsonNode friendsProfile = json(getAs(alice, "/api/social/v1/authors/" + bob.id())
                .andExpect(status().isOk()));
        assertThat(friendsProfile.get("friendshipStatus").asText()).isEqualTo("FRIENDS");

        // Unfollow removes edge & activity item
        JsonNode unfollowRes = json(deleteAs(alice, "/api/social/v1/authors/" + bob.id() + "/follow")
                .andExpect(status().isOk()));
        assertThat(unfollowRes.get("following").asBoolean()).isFalse();
        assertThat(unfollowRes.get("followerCount").asLong()).isZero();
        JsonNode bobActivityAfter = json(getAs(bob, "/api/v1/activity").andExpect(status().isOk()));
        assertThat(bobActivityAfter.path("items").toString()).doesNotContain("USER_FOLLOWED");
    }

    @Test
    public void blockingRemovesFollowEdgesInBothDirections() throws Exception {
        Actor a = newUser("A");
        Actor b = newUser("B");
        putAs(a, "/api/social/v1/authors/" + b.id() + "/follow", null).andExpect(status().isOk());
        putAs(b, "/api/social/v1/authors/" + a.id() + "/follow", null).andExpect(status().isOk());

        postAs(a, "/api/v1/users/" + b.id() + "/block", null).andExpect(status().is2xxSuccessful());

        assertThat(countRows("SELECT count(*) FROM user_follows")).isZero();
        getAs(a, "/api/social/v1/authors/" + b.id()).andExpect(status().isNotFound());
        getAs(b, "/api/social/v1/authors/" + a.id()).andExpect(status().isNotFound());

        deleteAs(a, "/api/v1/users/" + b.id() + "/block").andExpect(status().is2xxSuccessful());
        for (Actor actor : java.util.List.of(a, b)) {
            JsonNode activity = json(getAs(actor, "/api/v1/activity").andExpect(status().isOk()));
            assertThat(activity.path("items").toString()).doesNotContain("USER_FOLLOWED");
        }
    }

    @Test
    public void followCannotSlipPastAnUncommittedBlock(
            @Autowired TransactionTemplate transaction, @Autowired UserBlockService blocks) throws Exception {
        Actor a = newUser("Blocker");
        Actor b = newUser("Follower");
        try (var worker = Executors.newSingleThreadExecutor()) {
            var request = transaction.execute(status -> {
                blocks.block(a.id(), b.id());
                var follow = worker.submit(() -> putAs(b, "/api/social/v1/authors/" + a.id() + "/follow", null)
                        .andReturn().getResponse().getStatus());
                // Commit only once the other transaction has finished or is waiting on this block.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (!follow.isDone() && countRows("""
                        SELECT count(*) FROM pg_locks
                        WHERE NOT granted AND pg_backend_pid() = ANY(pg_blocking_pids(pid))
                        """) == 0) {
                    if (System.nanoTime() > deadline) throw new AssertionError("Follow never reached the block");
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                return follow;
            });
            assertThat(request.get(10, TimeUnit.SECONDS)).isEqualTo(404);
        }
        assertThat(countRows("SELECT count(*) FROM user_follows")).isZero();
        assertThat(countRows("SELECT count(*) FROM activity_notifications WHERE kind = 'USER_FOLLOWED'")).isZero();
    }
}
