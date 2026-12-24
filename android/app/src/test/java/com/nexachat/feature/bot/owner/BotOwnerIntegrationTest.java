package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.model.FreshTokenEvent;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import com.nexachat.feature.bot.owner.support.TokenWindowGuard;
import com.nexachat.feature.bot.owner.model.WebhookSecretDraft;
import com.nexachat.feature.bot.owner.support.WebhookSecretEditorGuard;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.BotPageDto;
import com.nexachat.feature.bot.repository.BotRepository;
import com.nexachat.feature.bot.viewmodel.BotsViewModel;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import com.nexachat.feature.bot.model.SlashCommandRules;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Row;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.ActionOutcome;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.Controller;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.GuardSecretSession;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.Tab;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.DeliveryDraft;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.Mutation;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.Rule;
import org.junit.Test;

/**
 * Cross-surface owner/chat integration evidence for plan 03-18 Task 2:
 * owner profile/commands saves invalidate confirmed conversation metadata and
 * resume refreshes produce new installed slash suggestions without per-letter
 * traffic; stale GET/page/session/receipt callbacks are fenced across switches;
 * uncertain create/rotate issuance needs explicit recovery and keeps fresh
 * tokens scoped; and failed/background webhook secret saves clear the editor,
 * draft, request and owned secure leases while preserving non-secret drafts.
 * Deterministic JVM seams only; no device/runtime certification is claimed.
 */
public final class BotOwnerIntegrationTest {
    @Rule public final InstantTaskExecutorRule taskExecutor = new InstantTaskExecutorRule();

    private static final String BOT_A = "11111111-1111-4111-8111-111111111111";
    private static final String BOT_B = "22222222-2222-4222-8222-222222222222";
    private static final String NEW_BOT_ID = "33333333-3333-4333-8333-333333333333";
    private static final String CHAT = "chat-a";
    private static final String WEBHOOK_URL = "https://bot.example.com/hook";
    private static final int OTHER_FLAG = 0x00000400;
    private static final SlashCommandRules.Eligibility ELIGIBLE =
            new SlashCommandRules.Eligibility(false, false, false, false, false);

    // ------------------------------------- owner save -> metadata -> chat

    @Test public void ownerSaveAndResumeDriveInstalledSuggestionsWithoutPerLetterTraffic() {
        OwnerFixture owner = new OwnerFixture();
        ChatFixture chat = new ChatFixture();
        chat.vm.initialize(CHAT);
        chat.repo.loads.get(0).success(conversation(chatBotA(1L, "help", "Old help")));
        owner.repo.lists.get(0).success(new OwnerBotPageDto(List.of(
                ownerBotA("My Bot", 1L, "help", "Old help")), null));
        assertTrue(owner.vm.selectBot(BOT_A));
        owner.repo.gets.get(0).success(ownerBotA("My Bot", 1L, "help", "Old help"));
        owner.vm.onHostForeground();
        long[] lastOwnerRevision = {owner.vm.getMetadataRevision()};

        // Initial installed slash suggestions come from complete confirmed metadata only.
        List<SlashCommandRules.Candidate> initial =
                SlashCommandRules.suggestions("/he", 3, chat.state().getConfirmed(), ELIGIBLE);
        assertEquals("help", initial.get(0).getCommand());
        SlashCommandRules.Candidate staleSelection = initial.get(0);
        BotsViewModel.CommandSelection staleSelectionHandle = chat.vm.selectCommand(
                CHAT, chat.state().getSessionEpoch(), staleSelection);
        assertNotNull(staleSelectionHandle);
        assertEquals(1, chat.repo.loads.size());

        // Owner profile save bumps metadata; ChatFragment-style observer notifies chat once.
        assertTrue(owner.vm.setProfileDraft("Renamed Bot", "New description", true));
        assertTrue(owner.vm.saveProfile());
        assertEquals(Mutation.UPDATE_PROFILE, owner.state().getPendingMutation());
        owner.repo.updates.get(0).success(ownerBotA("Renamed Bot", 2L, "help", "Old help"));
        assertEquals("Renamed Bot", owner.state().getConfirmed().getDisplayName());
        assertTrue(owner.state().getMetadataRevision() > lastOwnerRevision[0]);
        syncOwnerMetadataObserver(owner, chat, lastOwnerRevision);
        assertEquals(2, chat.repo.loads.size());

        // A second owner commands save while the first chat refresh is in flight is
        // coalesced into one follow-up request after the in-flight completion.
        assertTrue(owner.vm.setCommandsDraft(List.of(new Row("deploy", "Deploy now", null))));
        assertTrue(owner.vm.saveCommands());
        owner.repo.commandCalls.get(0).success(new CommandsDto(List.of(
                new CommandDto("deploy", "Deploy now", "/deploy@my_test_bot")), 3L));
        syncOwnerMetadataObserver(owner, chat, lastOwnerRevision);
        assertEquals("in-flight refresh absorbs the newer revision", 2, chat.repo.loads.size());

        chat.repo.loads.get(1).success(conversation(chatBotA(2L, "help", "Old help")));
        assertEquals("one coalesced follow-up starts after completion", 3, chat.repo.loads.size());
        assertNull("stale selection is rejected while refreshed metadata is loading",
                chat.vm.insertSelected("/help", staleSelectionHandle, ELIGIBLE));
        chat.repo.loads.get(2).success(conversation(chatBotA(3L, "deploy", "Deploy now")));
        assertNull("old help selection is invalid against the new command list",
                chat.vm.insertSelected("/help", staleSelectionHandle, ELIGIBLE));
        assertNull(chat.vm.selectCommand(CHAT, chat.state().getSessionEpoch(), staleSelection));
        assertEquals(Long.valueOf(3L),
                chat.state().getConfirmed().findBotById(BOT_A).getMetadataVersion());
        assertTrue(SlashCommandRules.suggestions("/he", 3, chat.state().getConfirmed(), ELIGIBLE)
                .isEmpty());
        List<SlashCommandRules.Candidate> fresh =
                SlashCommandRules.suggestions("/de", 3, chat.state().getConfirmed(), ELIGIBLE);
        assertEquals("deploy", fresh.get(0).getCommand());
        assertEquals("Deploy now", fresh.get(0).getDescription());
        SlashCommandRules.Candidate selected = chat.vm.currentCommandCandidate(
                BOT_A, "my_test_bot", "deploy");
        assertNotNull(selected);
        BotsViewModel.CommandSelection selection = chat.vm.selectCommand(
                CHAT, chat.state().getSessionEpoch(), selected);
        SlashCommandRules.Insertion insertion = chat.vm.insertSelected("/de @Bob", selection,
                ELIGIBLE);
        assertNotNull(insertion);
        assertEquals("/deploy@my_test_bot @Bob", insertion.getText());

        // Slash keystrokes stay local: suggestions never trigger conversation traffic.
        int loadsBeforeDraft = chat.repo.loads.size();
        for (String draft : List.of("/", "/d", "/de", "/dep", "/deploy")) {
            SlashCommandRules.suggestions(draft, draft.length(), chat.state().getConfirmed(),
                    ELIGIBLE);
        }
        assertEquals(loadsBeforeDraft, chat.repo.loads.size());

        // Chat resume refetches once per resume and keeps the refreshed installed suggestions.
        chat.vm.onHostPause();
        chat.vm.onHostResume();
        assertEquals(loadsBeforeDraft + 1, chat.repo.loads.size());
        chat.vm.onHostResume();
        assertEquals("resume is coalesced until pause", loadsBeforeDraft + 1,
                chat.repo.loads.size());
        chat.repo.loads.get(loadsBeforeDraft).success(
                conversation(chatBotA(3L, "deploy", "Deploy now")));
        assertTrue(SlashCommandRules.suggestions("/de", 3, chat.state().getConfirmed(), ELIGIBLE)
                .stream().anyMatch(candidate -> "deploy".equals(candidate.getCommand())));
    }

    // ------------------------------ stale GET/page/session/receipt fences

    @Test public void staleGetPageSessionAndReceiptCallbacksAreFencedAcrossSwitch() {
        OwnerFixture owner = new OwnerFixture();
        owner.repo.lists.get(0).success(new OwnerBotPageDto(
                List.of(ownerBotA("A", 1L, "help", "Help"),
                        ownerBotB("B", 1L, "ping", "Ping")), "cursor-1"));

        // Stale detail GET after selecting another bot cannot publish.
        assertTrue(owner.vm.selectBot(BOT_A));
        GetCall staleGet = owner.repo.gets.get(0);
        assertTrue(owner.vm.selectBot(BOT_B));
        assertTrue(staleGet.cancelled);
        staleGet.success(ownerBotA("A", 1L, "help", "Help"));
        assertNull(owner.state().getConfirmed());
        assertEquals(BOT_B, owner.state().getSelectedBotId());
        owner.repo.gets.get(1).success(ownerBotB("B", 1L, "ping", "Ping"));
        assertEquals(BOT_B, owner.state().getConfirmed().getId());

        // Stale pagination page after a newer list refresh is ignored.
        owner.vm.loadMore();
        assertEquals(2, owner.repo.lists.size());
        ListCall stalePage = owner.repo.lists.get(1);
        assertEquals("cursor-1", stalePage.cursor);
        owner.vm.refreshList();
        ListCall refreshedPage = owner.repo.lists.get(2);
        assertTrue(stalePage.cancelled);
        stalePage.success(new OwnerBotPageDto(List.of(
                ownerBot(NEW_BOT_ID, "old_page_bot", "Old", 1L, "help", "Help")), "cursor-2"));
        assertEquals(2, owner.state().getBots().size());
        refreshedPage.success(new OwnerBotPageDto(
                List.of(ownerBotA("A", 1L, "help", "Help"),
                        ownerBotB("B", 1L, "ping", "Ping")), null));
        assertNull(owner.state().getNextCursor());
        assertTrue(owner.state().getBots().stream()
                .noneMatch(bot -> NEW_BOT_ID.equals(bot.getId())));

        // Receipts are scoped to session/bot/operation and consumed once; a wrong
        // scope scrubs the event so a stale screen can never take it later.
        FreshTokenEvent[] receipt = new FreshTokenEvent[1];
        int[] deliveries = {0};
        owner.vm.setCredentialListener((botId, operationId, credential) -> {
            deliveries[0]++;
            receipt[0] = FreshTokenEvent.fromCredential(new FreshTokenEvent.Scope(
                    owner.state().getSessionEpoch(), botId, operationId), credential);
        });
        assertTrue(owner.vm.rotateToken(BOT_B));
        RotateCall firstRotate = owner.repo.rotates.get(0);
        firstRotate.success(new FreshBotCredentialDto(
                ownerBotB("B", 2L, "ping", "Ping"), "token_one", 2L));
        assertEquals(1, deliveries[0]);
        assertEquals("token_one", new String(receipt[0].take(
                owner.state().getSessionEpoch(), BOT_B, firstRotate.idempotencyKey)));
        assertNull(receipt[0].take(owner.state().getSessionEpoch(), BOT_B,
                firstRotate.idempotencyKey));

        assertTrue(owner.vm.rotateToken(BOT_B));
        RotateCall secondRotate = owner.repo.rotates.get(1);
        secondRotate.success(new FreshBotCredentialDto(
                ownerBotB("B", 3L, "ping", "Ping"), "token_two", 3L));
        FreshTokenEvent scoped = receipt[0];
        assertNull("wrong bot scope must not consume", scoped.take(
                owner.state().getSessionEpoch(), BOT_A, secondRotate.idempotencyKey));
        assertTrue(scoped.isCleared());
        assertNull("scrubbed event cannot be retried", scoped.take(
                owner.state().getSessionEpoch(), BOT_B, secondRotate.idempotencyKey));

        // A pending rotation and chat GET from the old session cannot publish after switch.
        assertTrue(owner.vm.rotateToken(BOT_B));
        RotateCall staleRotate = owner.repo.rotates.get(2);
        FreshCredentialDtoHolder staleCredential = new FreshCredentialDtoHolder();
        ChatFixture chat = new ChatFixture();
        chat.vm.initialize(CHAT);
        chat.repo.loads.get(0).success(conversation(chatBotA(1L, "help", "Help")));
        chat.vm.refresh();
        LoadCall staleChatLoad = chat.repo.loads.get(1);
        FreshTokenEvent oldReceipt = new FreshTokenEvent(new FreshTokenEvent.Scope(
                1L, BOT_B, secondRotate.idempotencyKey), new char[]{'o', 'l', 'd'});
        int beforeSwitchDeliveries = deliveries[0];

        owner.session.change(2L, true);
        chat.session.change(2L, true);
        assertTrue(staleRotate.cancelled);
        assertTrue(staleChatLoad.cancelled);
        assertEquals(2L, owner.state().getSessionEpoch());
        assertTrue(owner.state().getBots().isEmpty());
        assertNull(owner.state().getConfirmed());
        assertTrue(chat.state().getConfirmed() == null);
        oldReceipt.onSessionChanged();
        assertNull("session switch scrubs a stale receipt", oldReceipt.take(
                new FreshTokenEvent.Scope(2L, BOT_B, secondRotate.idempotencyKey)));

        staleCredential.credential = new FreshBotCredentialDto(
                ownerBotB("B", 4L, "ping", "Ping"), "late_token", 4L);
        staleRotate.success(staleCredential.credential);
        assertEquals("late old-session receipt is dropped", beforeSwitchDeliveries, deliveries[0]);
        assertTrue(staleCredential.credential.isConsumed());
        staleChatLoad.success(conversation(chatBotA(1L, "help", "Help")));
        assertNull(chat.state().getConfirmed());

        // Fresh session callbacks publish; the stale receipt scope remains unusable.
        assertEquals(4, owner.repo.lists.size());
        owner.repo.lists.get(3).success(new OwnerBotPageDto(
                List.of(ownerBotB("B", 4L, "ping", "Ping")), null));
        assertEquals(1, owner.state().getBots().size());
        assertEquals(3, chat.repo.loads.size());
        chat.repo.loads.get(2).success(conversation(chatBotA(2L, "help", "Help")));
        assertNotNull(chat.state().getConfirmed());
        assertNull(oldReceipt.take(new FreshTokenEvent.Scope(
                owner.state().getSessionEpoch(), BOT_B, secondRotate.idempotencyKey)));
    }

    // ----------------------- uncertain issuance + explicit recovery

    @Test public void uncertainIssuanceNeedsExplicitRecoveryAndKeepsTokenScoped() {
        OwnerFixture owner = new OwnerFixture();
        owner.repo.lists.get(0).success(new OwnerBotPageDto(List.of(), null));
        FreshTokenEvent[] receipt = new FreshTokenEvent[1];
        int[] deliveries = {0};
        owner.vm.setCredentialListener((botId, operationId, credential) -> {
            deliveries[0]++;
            receipt[0] = FreshTokenEvent.fromCredential(new FreshTokenEvent.Scope(
                    owner.state().getSessionEpoch(), botId, operationId), credential);
        });

        // Uncertain create: operation id retained, duplicate create blocked, no auto retry.
        assertTrue(owner.vm.createBot("new_test_bot", "New Bot", "Desc"));
        CreateCall create = owner.repo.creates.get(0);
        String createOperation = create.idempotencyKey;
        assertNotNull(createOperation);
        create.fail(MyBotsRepository.Failure.offline(true));
        assertTrue(owner.state().isCreateUncertain());
        assertEquals(createOperation, owner.state().getCreateOperationId());
        assertTrue(owner.state().isMutationUncertain());
        assertFalse(owner.vm.createBot("new_test_bot", "New Bot", "Desc"));
        assertEquals(1, owner.repo.creates.size());
        assertEquals(0, deliveries[0]);

        // Explicit reconciliation: refresh list until the created username appears.
        owner.vm.refreshList();
        owner.repo.lists.get(1).success(new OwnerBotPageDto(List.of(), null));
        assertTrue(owner.state().isCreateUncertain());
        owner.vm.refreshList();
        OwnerBotDto created = ownerBot(NEW_BOT_ID, "new_test_bot", "New Bot", 1L,
                "help", "Help");
        owner.repo.lists.get(2).success(new OwnerBotPageDto(List.of(created), null));
        assertFalse(owner.state().isCreateUncertain());
        assertNull(owner.state().getCreateOperationId());
        assertFalse(owner.state().isMutationUncertain());
        assertEquals("module never auto-retried create", 1, owner.repo.creates.size());

        // Uncertain rotate: old operation retained, further rotations blocked until reconcile.
        assertTrue(owner.vm.selectBot(NEW_BOT_ID));
        owner.repo.gets.get(0).success(created);
        assertTrue(owner.vm.rotateToken(NEW_BOT_ID));
        RotateCall uncertainRotate = owner.repo.rotates.get(0);
        String uncertainOperation = uncertainRotate.idempotencyKey;
        uncertainRotate.fail(MyBotsRepository.Failure.offline(true));
        assertTrue(owner.state().isMutationUncertain());
        assertEquals(NEW_BOT_ID, owner.state().getUncertainBotId());
        assertEquals(uncertainOperation, owner.state().getUncertainOperationId());
        assertFalse(owner.vm.rotateToken(NEW_BOT_ID, "explicit-key-blocked"));
        assertEquals(1, owner.repo.rotates.size());
        assertEquals(0, deliveries[0]);

        assertTrue(owner.vm.refreshBot());
        owner.repo.gets.get(1).success(created);
        assertFalse(owner.state().isMutationUncertain());

        // Explicit new rotate uses a fresh operation id and delivers a scoped one-time event.
        String explicitOperation = "explicit-rotate-key-2";
        assertTrue(owner.vm.rotateToken(NEW_BOT_ID, explicitOperation));
        RotateCall explicitRotate = owner.repo.rotates.get(1);
        assertNotEquals("explicit rotate uses a new operation", uncertainOperation,
                explicitRotate.idempotencyKey);
        FreshBotCredentialDto explicitCredential = new FreshBotCredentialDto(
                ownerBot(NEW_BOT_ID, "new_test_bot", "New Bot", 2L, "help", "Help"),
                "explicit_token", 2L);
        explicitRotate.success(explicitCredential);
        assertEquals(1, deliveries[0]);
        assertTrue(explicitCredential.isConsumed());
        assertNotNull(receipt[0]);
        ScopedTake taken = new ScopedTake();
        char[] token = receipt[0].take(owner.state().getSessionEpoch(), NEW_BOT_ID,
                explicitOperation);
        taken.accepted = token != null;
        assertEquals("explicit_token", new String(token));
        assertNull(receipt[0].take(owner.state().getSessionEpoch(), NEW_BOT_ID,
                explicitOperation));
        assertFalse(owner.vm.getCurrentState().toString().contains("explicit_token"));
        assertFalse(receipt[0].toString().contains("explicit_token"));
        assertEquals(1, deliveries[0]);
    }

    // ------------------- secret failed save/background cleanup + leases

    @Test public void secretFailedSaveAndBackgroundClearEditorDraftRequestAndLeases() {
        SecretFixture f = new SecretFixture();
        f.sync();
        f.repo.lists.get(0).success(new OwnerBotPageDto(
                List.of(ownerBotA("My Bot", 1L, "help", "Help")), null));
        f.sync();
        assertTrue(f.controller.openBot(BOT_A));
        f.repo.gets.get(0).success(ownerBotA("My Bot", 1L, "help", "Help"));
        f.sync();
        assertNotNull(f.vm.getCurrentState().getConfirmed());

        // An overlapping credential owner keeps its secure lease across editor cleanup.
        TokenWindowGuard.Lease overlapping = f.windowGuard.acquire(f.window);
        assertEquals(1, f.windowGuard.activeLeases(f.window));
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, f.window.flags);
        f.controller.selectTab(Tab.DELIVERY);
        assertTrue(f.controller.isSecretEditorActive());
        assertEquals(2, f.windowGuard.activeLeases(f.window));
        assertFalse(f.editor.saveEnabled);
        assertFalse(f.editor.freezesText);
        assertFalse(f.editor.saveFromParent);
        assertTrue(f.controller.onDeliveryModeChanged(MyBotsViewModel.MODE_WEBHOOK));
        assertTrue(f.controller.onDeliveryUrlChanged(WEBHOOK_URL));
        assertTrue(f.controller.onDeliveryActionChanged(WebhookSecretDraft.Action.REPLACE));
        assertTrue(f.controller.onDeliverySecretChanged("secret_one_1"));
        f.editor.text = "secret_one_1";
        assertEquals(0, f.repo.putWebhooks.size());

        ActionOutcome started = f.controller.saveDelivery();
        assertTrue(started.started());
        PutWebhookCall firstCall = f.repo.putWebhooks.get(0);
        assertEquals("secret_one_1", firstCall.request.getSecretToken());
        assertEquals(WEBHOOK_URL, firstCall.request.getUrl());
        assertEquals(OwnerBotDtos.SECRET_ACTION_REPLACE, firstCall.request.getSecretAction());
        f.sync();

        // Failed save: editor/draft/request/owned lease clear; non-secret draft survives.
        firstCall.fail(MyBotsRepository.Failure.offline(true));
        f.sync();
        assertNull("request secret clears on failure", firstCall.request.getSecretToken());
        assertFalse("editor inactive", f.controller.isSecretEditorActive());
        assertTrue(f.editor.text.isEmpty());
        assertFalse(f.guard.hasSecret());
        assertEquals("overlapping owner lease remains", 1, f.windowGuard.activeLeases(f.window));
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, f.window.flags);
        assertEquals(MyBotsViewModel.MODE_WEBHOOK,
                f.vm.getCurrentState().getDeliveryDraft().getMode());
        assertEquals(WEBHOOK_URL, f.vm.getCurrentState().getDeliveryDraft().getUrl());
        assertEquals(OwnerBotDtos.SECRET_ACTION_REPLACE,
                f.vm.getCurrentState().getDeliveryDraft().getSecretAction());
        assertEquals("POLLING", f.vm.getCurrentState().getConfirmed().getDelivery().getMode());
        assertTrue(f.vm.getCurrentState().isMutationUncertain());
        assertEquals(BOT_A, f.vm.getCurrentState().getUncertainBotId());
        assertEquals("no automatic secret retry", 1, f.repo.putWebhooks.size());
        ActionOutcome blockedWhileUncertain = f.controller.saveDelivery();
        assertTrue(blockedWhileUncertain.blocked());
        assertEquals(1, f.repo.putWebhooks.size());
        overlapping.release();
        assertEquals(0, f.windowGuard.activeLeases(f.window));
        assertEquals(OTHER_FLAG, f.window.flags);

        // Explicit reconcile via detail refresh re-enables a fresh secret entry.
        assertTrue(f.vm.refreshBot());
        f.repo.gets.get(1).success(ownerBotA("My Bot", 1L, "help", "Help"));
        f.sync();
        assertFalse(f.vm.getCurrentState().isMutationUncertain());
        f.controller.selectTab(Tab.DELIVERY);
        assertTrue(f.controller.isSecretEditorActive());
        assertTrue(f.controller.onDeliverySecretChanged("secret_two_2"));
        f.editor.text = "secret_two_2";
        ActionOutcome secondStarted = f.controller.saveDelivery();
        assertTrue(secondStarted.started());
        PutWebhookCall secondCall = f.repo.putWebhooks.get(1);
        assertEquals("secret_two_2", secondCall.request.getSecretToken());
        f.sync();

        // Background clears editor/draft/request/lease and cancels the pending secret mutation.
        f.controller.onBackground();
        assertTrue(secondCall.cancelled);
        assertNull("background clears request secret", secondCall.request.getSecretToken());
        assertFalse(f.controller.isSecretEditorActive());
        assertTrue(f.editor.text.isEmpty());
        assertFalse(f.guard.hasSecret());
        assertEquals(0, f.windowGuard.activeLeases(f.window));
        assertEquals(OTHER_FLAG, f.window.flags);
        assertFalse(f.vm.getCurrentState().isForeground());
        assertTrue(f.vm.getCurrentState().isMutationUncertain());
        assertEquals(BOT_A, f.vm.getCurrentState().getUncertainBotId());
        assertEquals(MyBotsViewModel.MODE_WEBHOOK,
                f.vm.getCurrentState().getDeliveryDraft().getMode());
        assertEquals(WEBHOOK_URL, f.vm.getCurrentState().getDeliveryDraft().getUrl());
        assertEquals(OwnerBotDtos.SECRET_ACTION_REPLACE,
                f.vm.getCurrentState().getDeliveryDraft().getSecretAction());
        assertEquals("POLLING", f.vm.getCurrentState().getConfirmed().getDelivery().getMode());
        secondCall.success(webhookDelivery(true));
        f.sync();
        assertEquals("late success after background is ignored",
                "POLLING", f.vm.getCurrentState().getConfirmed().getDelivery().getMode());
        assertTrue(f.vm.getCurrentState().isMutationUncertain());
        assertEquals(2, f.repo.putWebhooks.size());
    }

    // ------------------------------------------------------------- fixtures

    private static void syncOwnerMetadataObserver(OwnerFixture owner, ChatFixture chat,
                                                  long[] lastRevision) {
        MyBotsViewModel.State state = owner.vm.getUiState().getValue();
        if (state == null) {
            state = owner.vm.getCurrentState();
        }
        long revision = state.getMetadataRevision();
        if (revision > lastRevision[0]) {
            lastRevision[0] = revision;
            chat.vm.notifyOwnerMetadataChanged(state.getMetadataChangedBotId());
        }
    }

    private static OwnerBotDto ownerBotA(String displayName, long version, String command,
                                         String description) {
        return ownerBot(BOT_A, "my_test_bot", displayName, version, command, description);
    }

    private static OwnerBotDto ownerBotB(String displayName, long version, String command,
                                         String description) {
        return ownerBot(BOT_B, "other_bot", displayName, version, command, description);
    }

    private static OwnerBotDto ownerBot(String id, String username, String displayName,
                                        long version, String command, String description) {
        return new OwnerBotDto(id, username, displayName, "Bot description", true,
                List.of(new CommandDto(command, description,
                        "/" + command + "@" + username + " <text>")),
                version, true, 2L, "2026-12-23T00:00:00Z", polling());
    }

    private static DeliveryDto polling() {
        return new DeliveryDto("POLLING", null, false, 0L, 0L, null, null, null, null, 0L);
    }

    private static DeliveryDto webhookDelivery(boolean configured) {
        return new DeliveryDto("WEBHOOK", WEBHOOK_URL, configured, 0L, 0L,
                null, null, null, null, 1L);
    }

    private static BotDto chatBotA(long version, String command, String description) {
        return new BotDto(BOT_A, "my_test_bot", "My Bot", "Bot description", true,
                List.of(new BotDto.Command(command, description,
                        "/" + command + "@my_test_bot <text>")),
                BotDto.KIND_EXTERNAL, Boolean.TRUE, version);
    }

    private static ConversationBotsDto conversation(BotDto... bots) {
        return new ConversationBotsDto(List.of(bots), true, true, null);
    }

    private static final class ScopedTake {
        boolean accepted;
    }

    private static final class FreshCredentialDtoHolder {
        FreshBotCredentialDto credential;
    }

    private static final class OwnerFixture {
        final FakeOwnerRepository repo = new FakeOwnerRepository();
        final FakeOwnerSession session = new FakeOwnerSession();
        final MyBotsViewModel vm;

        OwnerFixture() {
            vm = new MyBotsViewModel(repo, session, Runnable::run);
        }

        MyBotsViewModel.State state() { return vm.getCurrentState(); }
    }

    private static final class ChatFixture {
        final FakeBotRepository repo = new FakeBotRepository();
        final FakeBotSession session = new FakeBotSession();
        final BotsViewModel vm;

        ChatFixture() {
            vm = new BotsViewModel(repo, session, Runnable::run);
        }

        BotsViewModel.State state() { return vm.getCurrentState(); }
    }

    private static final class SecretFixture {
        final FakeOwnerRepository repo = new FakeOwnerRepository();
        final FakeOwnerSession session = new FakeOwnerSession();
        final MyBotsViewModel vm;
        final TokenWindowGuard windowGuard = new TokenWindowGuard();
        final FakeWindow window = new FakeWindow(OTHER_FLAG);
        final FakeEditor editor = new FakeEditor();
        final FakeContainer container = new FakeContainer();
        final WebhookSecretEditorGuard guard;
        final GuardSecretSession secretSession;
        final Controller controller;

        SecretFixture() {
            vm = new MyBotsViewModel(repo, session, Runnable::run);
            guard = new WebhookSecretEditorGuard(windowGuard, window, editor, container);
            secretSession = new GuardSecretSession(guard);
            controller = new Controller(vm, secretSession, (event, scope) -> { });
        }

        void sync() { controller.update(vm.getCurrentState()); }
    }

    private static final class FakeOwnerSession implements MyBotsViewModel.SessionSource {
        MyBotsViewModel.SessionStamp stamp = new MyBotsViewModel.SessionStamp(1L, true);
        MyBotsViewModel.SessionListener listener;
        boolean unsubscribed;

        public MyBotsRepository.Cancellable subscribe(MyBotsViewModel.SessionListener listener) {
            this.listener = listener;
            listener.onSession(stamp);
            return () -> { unsubscribed = true; this.listener = null; };
        }

        public synchronized boolean runIfCurrent(MyBotsViewModel.SessionStamp expected,
                                                 Runnable action) {
            if (!stamp.equals(expected)) return false;
            action.run();
            return true;
        }

        synchronized void change(long epoch, boolean active) {
            stamp = new MyBotsViewModel.SessionStamp(epoch, active);
            if (listener != null) listener.onSession(stamp);
        }
    }

    private static final class FakeBotSession implements BotsViewModel.SessionSource {
        BotsViewModel.SessionStamp stamp = new BotsViewModel.SessionStamp(1L, true);
        BotsViewModel.SessionListener listener;

        public BotRepository.Cancellable subscribe(BotsViewModel.SessionListener listener) {
            this.listener = listener;
            listener.onSession(stamp);
            return () -> { this.listener = null; };
        }

        public synchronized boolean runIfCurrent(BotsViewModel.SessionStamp expected,
                                                 Runnable action) {
            if (!stamp.equals(expected)) return false;
            action.run();
            return true;
        }

        synchronized void change(long epoch, boolean active) {
            stamp = new BotsViewModel.SessionStamp(epoch, active);
            if (listener != null) listener.onSession(stamp);
        }
    }

    private abstract static class FakeCall implements MyBotsRepository.Cancellable {
        boolean cancelled;
        public void cancel() { cancelled = true; }
    }

    private static final class CreateCall extends FakeCall {
        final String idempotencyKey;
        final CreateBotRequest request;
        final MyBotsRepository.Callback<FreshBotCredentialDto> callback;
        CreateCall(String idempotencyKey, CreateBotRequest request,
                   MyBotsRepository.Callback<FreshBotCredentialDto> callback) {
            this.idempotencyKey = idempotencyKey;
            this.request = request;
            this.callback = callback;
        }
        void success(FreshBotCredentialDto credential) { callback.onSuccess(credential); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class ListCall extends FakeCall {
        final int limit;
        final String cursor;
        final MyBotsRepository.Callback<OwnerBotPageDto> callback;
        ListCall(int limit, String cursor, MyBotsRepository.Callback<OwnerBotPageDto> callback) {
            this.limit = limit;
            this.cursor = cursor;
            this.callback = callback;
        }
        void success(OwnerBotPageDto page) { callback.onSuccess(page); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class GetCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<OwnerBotDto> callback;
        GetCall(String botId, MyBotsRepository.Callback<OwnerBotDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success(OwnerBotDto bot) { callback.onSuccess(bot); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class UpdateCall extends FakeCall {
        final String botId;
        final PatchBotRequest request;
        final MyBotsRepository.Callback<OwnerBotDto> callback;
        UpdateCall(String botId, PatchBotRequest request,
                   MyBotsRepository.Callback<OwnerBotDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }
        void success(OwnerBotDto bot) { callback.onSuccess(bot); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class CommandsCall extends FakeCall {
        final String botId;
        final CommandsRequest request;
        final MyBotsRepository.Callback<CommandsDto> callback;
        CommandsCall(String botId, CommandsRequest request,
                     MyBotsRepository.Callback<CommandsDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }
        void success(CommandsDto commands) { callback.onSuccess(commands); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class RotateCall extends FakeCall {
        final String botId;
        final String idempotencyKey;
        final MyBotsRepository.Callback<FreshBotCredentialDto> callback;
        RotateCall(String botId, String idempotencyKey,
                   MyBotsRepository.Callback<FreshBotCredentialDto> callback) {
            this.botId = botId;
            this.idempotencyKey = idempotencyKey;
            this.callback = callback;
        }
        void success(FreshBotCredentialDto credential) { callback.onSuccess(credential); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class RevokeCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<OwnerBotDto> callback;
        RevokeCall(String botId, MyBotsRepository.Callback<OwnerBotDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success(OwnerBotDto bot) { callback.onSuccess(bot); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class DeleteCall extends FakeCall {
        final String botId;
        final MyBotsRepository.CompletionCallback callback;
        DeleteCall(String botId, MyBotsRepository.CompletionCallback callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success() { callback.onSuccess(); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class PutWebhookCall extends FakeCall {
        final String botId;
        final WebhookRequest request;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        PutWebhookCall(String botId, WebhookRequest request,
                       MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }
        void success(DeliveryDto delivery) { callback.onSuccess(delivery); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class DeleteWebhookCall extends FakeCall {
        final String botId;
        final boolean dropPendingUpdates;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        DeleteWebhookCall(String botId, boolean dropPendingUpdates,
                          MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.dropPendingUpdates = dropPendingUpdates;
            this.callback = callback;
        }
        void success(DeliveryDto delivery) { callback.onSuccess(delivery); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class DeliveryCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        DeliveryCall(String botId, MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success(DeliveryDto delivery) { callback.onSuccess(delivery); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class FakeOwnerRepository implements MyBotsRepository {
        final List<ListCall> lists = new ArrayList<>();
        final List<CreateCall> creates = new ArrayList<>();
        final List<GetCall> gets = new ArrayList<>();
        final List<UpdateCall> updates = new ArrayList<>();
        final List<CommandsCall> commandCalls = new ArrayList<>();
        final List<RotateCall> rotates = new ArrayList<>();
        final List<RevokeCall> revokes = new ArrayList<>();
        final List<DeleteCall> deletes = new ArrayList<>();
        final List<PutWebhookCall> putWebhooks = new ArrayList<>();
        final List<DeleteWebhookCall> deleteWebhooks = new ArrayList<>();
        final List<DeliveryCall> deliveries = new ArrayList<>();

        public Cancellable listBots(int limit, String cursor, Callback<OwnerBotPageDto> callback) {
            ListCall call = new ListCall(limit, cursor, callback);
            lists.add(call);
            return call;
        }
        public Cancellable createBot(String idempotencyKey, CreateBotRequest request,
                                     Callback<FreshBotCredentialDto> callback) {
            CreateCall call = new CreateCall(idempotencyKey, request, callback);
            creates.add(call);
            return call;
        }
        public Cancellable getBot(String botId, Callback<OwnerBotDto> callback) {
            GetCall call = new GetCall(botId, callback);
            gets.add(call);
            return call;
        }
        public Cancellable updateBot(String botId, PatchBotRequest request,
                                     Callback<OwnerBotDto> callback) {
            UpdateCall call = new UpdateCall(botId, request, callback);
            updates.add(call);
            return call;
        }
        public Cancellable replaceCommands(String botId, CommandsRequest request,
                                           Callback<CommandsDto> callback) {
            CommandsCall call = new CommandsCall(botId, request, callback);
            commandCalls.add(call);
            return call;
        }
        public Cancellable rotateToken(String botId, String idempotencyKey,
                                       Callback<FreshBotCredentialDto> callback) {
            RotateCall call = new RotateCall(botId, idempotencyKey, callback);
            rotates.add(call);
            return call;
        }
        public Cancellable revokeToken(String botId, Callback<OwnerBotDto> callback) {
            RevokeCall call = new RevokeCall(botId, callback);
            revokes.add(call);
            return call;
        }
        public Cancellable deleteBot(String botId, CompletionCallback callback) {
            DeleteCall call = new DeleteCall(botId, callback);
            deletes.add(call);
            return call;
        }
        public Cancellable putWebhook(String botId, WebhookRequest request,
                                      Callback<DeliveryDto> callback) {
            PutWebhookCall call = new PutWebhookCall(botId, request, callback);
            putWebhooks.add(call);
            return call;
        }
        public Cancellable deleteWebhook(String botId, boolean dropPendingUpdates,
                                         Callback<DeliveryDto> callback) {
            DeleteWebhookCall call = new DeleteWebhookCall(botId, dropPendingUpdates, callback);
            deleteWebhooks.add(call);
            return call;
        }
        public Cancellable getDelivery(String botId, Callback<DeliveryDto> callback) {
            DeliveryCall call = new DeliveryCall(botId, callback);
            deliveries.add(call);
            return call;
        }
    }

    private static final class LoadCall implements BotRepository.Cancellable {
        final String conversationId;
        final BotRepository.Callback callback;
        boolean cancelled;
        LoadCall(String conversationId, BotRepository.Callback callback) {
            this.conversationId = conversationId;
            this.callback = callback;
        }
        public void cancel() { cancelled = true; }
        void success(ConversationBotsDto data) { callback.onSuccess(data); }
        void fail(BotRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class FakeBotRepository implements BotRepository {
        final List<LoadCall> loads = new ArrayList<>();

        public Cancellable catalog(CatalogCallback callback) {
            throw new AssertionError("catalog not expected");
        }
        public Cancellable load(String conversationId, Callback callback) {
            LoadCall call = new LoadCall(conversationId, callback);
            loads.add(call);
            return call;
        }
        public Cancellable setInstalled(String conversationId, String username, boolean installed,
                                        Callback callback) {
            throw new AssertionError("setInstalled not expected");
        }
        public Cancellable discover(String query, int limit, String cursor,
                                    DiscoveryCallback callback) {
            throw new AssertionError("discovery not expected on slash edits");
        }
    }

    private static final class FakeWindow implements TokenWindowGuard.SecureWindow {
        int flags;
        FakeWindow(int flags) { this.flags = flags; }
        public int getFlags() { return flags; }
        public void setFlags(int flags) { this.flags = flags; }
    }

    private static final class FakeEditor implements WebhookSecretEditorGuard.EditorPort {
        boolean saveEnabled = true;
        boolean freezesText = true;
        boolean saveFromParent = true;
        int importantForAutofill;
        String[] autofillHints = new String[]{"username"};
        int inputType;
        int imeOptions;
        String text = "";
        int clearCount;

        public void setSaveEnabled(boolean enabled) { saveEnabled = enabled; }
        public void setFreezesText(boolean freezesText) { this.freezesText = freezesText; }
        public void setSaveFromParentEnabled(boolean enabled) { saveFromParent = enabled; }
        public void setImportantForAutofill(int mode) { importantForAutofill = mode; }
        public void setAutofillHints(String[] hints) { autofillHints = hints; }
        public void setInputType(int inputType) { this.inputType = inputType; }
        public void setImeOptions(int imeOptions) { this.imeOptions = imeOptions; }
        public void clearText() { clearCount++; text = ""; }
        public void clearFocus() { }
    }

    private static final class FakeContainer implements WebhookSecretEditorGuard.ContainerPort {
        boolean saveFromParent = true;
        int importantForAutofill;
        public void setSaveFromParentEnabled(boolean enabled) { saveFromParent = enabled; }
        public void setImportantForAutofill(int mode) { importantForAutofill = mode; }
    }
}
