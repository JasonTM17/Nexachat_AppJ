package com.nexachat.feature.bot.owner.viewmodel;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Row;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.DeliveryDraft;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.Mutation;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandRequest;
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
import java.util.Locale;
import java.util.concurrent.Executor;
import org.junit.Rule;
import org.junit.Test;

public final class MyBotsViewModelTest {
    @Rule public final InstantTaskExecutorRule taskExecutor = new InstantTaskExecutorRule();

    private static final String BOT_A = "11111111-1111-4111-8111-111111111111";
    private static final String BOT_B = "22222222-2222-4222-8222-222222222222";
    private static final String NEW_BOT_ID = "33333333-3333-4333-8333-333333333333";
    private static final String WEBHOOK_URL = "https://bot.example.com/hook";

    @Test public void loadsListAndDetailWithConfirmedScopesAndInitialDrafts() {
        Fixture f = new Fixture(Runnable::run);
        assertTrue(f.state().isSessionActive());
        assertTrue(f.state().isLoadingList());
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(botA(), botB()), "next-cursor"));
        assertEquals(2, f.state().getBots().size());
        assertEquals("next-cursor", f.state().getNextCursor());
        assertFalse(f.state().isLoadingList());

        assertTrue(f.vm.selectBot(BOT_A));
        assertTrue(f.state().isLoadingDetail());
        f.repo.gets.get(0).success(botA());
        assertFalse(f.state().isLoadingDetail());
        assertNotNull(f.state().getConfirmed());
        assertEquals(BOT_A, f.state().getConfirmed().getId());
        assertEquals("My Bot", f.state().getProfileDraft().getDisplayName());
        assertEquals("help", f.state().getCommandsDraft().get(0).getCommand());
        assertEquals(" [topic]", f.state().getCommandsDraft().get(0).getUsageSuffix());
        assertEquals("POLLING", f.state().getDeliveryDraft().getMode());
        assertEquals("REPLACE", f.state().getDeliveryDraft().getSecretAction());
        assertFalse(f.state().getDeliveryDraft().isDropPendingUpdates());
    }

    @Test public void draftEditsNeverIssueNetworkRequests() {
        Fixture f = loadedDetail();
        int before = f.repo.total();
        assertTrue(f.vm.setProfileDraft("Name", "Desc", true));
        assertTrue(f.vm.setProfileDraft("Name 2", "Desc 2", false));
        assertTrue(f.vm.setCommandsDraft(List.of(new Row("echo", "Echo", null))));
        assertTrue(f.vm.setDeliveryDraft(
                new DeliveryDraft(MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL, "REPLACE", false)));
        assertTrue(f.vm.setDeliveryDraft(
                new DeliveryDraft(MyBotsViewModel.MODE_POLLING, null, "KEEP", true)));
        assertEquals(before, f.repo.total());
    }

    @Test public void staleAccountCallbacksCannotOverwriteAfterSessionChange() {
        Fixture f = loadedDetail();
        f.vm.refreshList();
        f.vm.refreshDelivery();
        assertTrue(f.vm.rotateToken(BOT_A));
        ListCall oldList = f.repo.lists.get(1);
        DeliveryCall oldDelivery = f.repo.deliveries.get(0);
        RotateCall oldRotate = f.repo.rotates.get(0);
        assertTrue(oldDelivery.cancelled);

        f.session.change(2L, true);
        assertEquals(2L, f.state().getSessionEpoch());
        assertTrue(f.state().getBots().isEmpty());
        assertNull(f.state().getSelectedBotId());
        assertNull(f.state().getConfirmed());
        assertNull(f.state().getProfileDraft());
        assertTrue(oldList.cancelled);
        assertTrue(oldRotate.cancelled);

        oldList.success(new OwnerBotPageDto(List.of(botB()), null));
        oldDelivery.success(webhookDelivery(true));
        FreshBotCredentialDto staleCredential = new FreshBotCredentialDto(botA(), "stale_token", 9L);
        oldRotate.success(staleCredential);
        assertEquals(2L, f.state().getSessionEpoch());
        assertTrue(f.state().getBots().isEmpty());
        assertNull(f.state().getConfirmed());
        assertNull(f.state().getSelectedBotId());
        assertTrue("stale credential token must be consumed", staleCredential.isConsumed());
    }

    @Test public void oldBotDetailAndMutationCallbacksIgnoredAfterSelectingAnotherBot() {
        Fixture f = new Fixture(Runnable::run);
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(botA(), botB()), null));
        assertTrue(f.vm.selectBot(BOT_A));
        GetCall oldGet = f.repo.gets.get(0);
        assertTrue(f.vm.selectBot(BOT_B));
        assertTrue(oldGet.cancelled);
        oldGet.success(botA());
        assertNull(f.state().getConfirmed());
        assertEquals(BOT_B, f.state().getSelectedBotId());
        f.repo.gets.get(1).success(botB());
        assertEquals(BOT_B, f.state().getConfirmed().getId());

        f.vm.setProfileDraft("Changed B", "Desc", true);
        assertTrue(f.vm.saveProfile());
        UpdateCall oldMutation = f.repo.updates.get(0);
        assertTrue(f.vm.selectBot(BOT_A));
        GetCall getA = f.repo.gets.get(2);
        assertTrue(oldMutation.cancelled);
        oldMutation.success(botB());
        assertNull(f.state().getConfirmed());
        getA.success(botA());
        assertEquals(BOT_A, f.state().getConfirmed().getId());
        assertEquals(1, f.repo.updates.size());
    }

    @Test public void profileSuccessUpdatesConfirmedListDraftAndMetadataRevision() {
        Fixture f = loadedDetail();
        long revision = f.state().getMetadataRevision();
        f.vm.setProfileDraft("Renamed Bot", "New description", false);
        assertTrue(f.vm.saveProfile());
        UpdateCall call = f.repo.updates.get(0);
        assertEquals(BOT_A, call.botId);
        assertEquals("Renamed Bot", call.request.getDisplayName());
        assertEquals("New description", call.request.getDescription());
        assertEquals(Boolean.FALSE, call.request.getEnabled());
        call.success(botAWith("Renamed Bot", "New description", false, polling()));
        assertEquals("Renamed Bot", f.state().getConfirmed().getDisplayName());
        assertEquals(false, f.state().getConfirmed().isEnabled());
        assertEquals("Renamed Bot", f.state().getProfileDraft().getDisplayName());
        assertEquals("Renamed Bot", f.state().getBots().get(0).getDisplayName());
        assertEquals(revision + 1, f.state().getMetadataRevision());
        assertEquals(BOT_A, f.state().getMetadataChangedBotId());
        assertNull(f.state().getPendingMutation());
    }

    @Test public void recoverableProfileFailurePreservesConfirmedAndNonSecretDraft() {
        Fixture f = loadedDetail();
        f.vm.setProfileDraft("Draft Name", "Draft description", false);
        assertTrue(f.vm.saveProfile());
        f.repo.updates.get(0).fail(MyBotsRepository.Failure.offline(false));
        assertEquals("My Bot", f.state().getConfirmed().getDisplayName());
        assertEquals(true, f.state().getConfirmed().isEnabled());
        assertEquals("Draft Name", f.state().getProfileDraft().getDisplayName());
        assertEquals("Draft description", f.state().getProfileDraft().getDescription());
        assertEquals(Boolean.FALSE, f.state().getProfileDraft().getEnabled());
        assertNotNull(f.state().getMutationError());
        assertNull(f.state().getPendingMutation());
        assertEquals("no automatic retry", 1, f.repo.updates.size());
    }

    @Test public void recoverableDetailRefreshFailureRetainsConfirmedAndDraft() {
        Fixture f = loadedDetail();
        f.vm.setProfileDraft("Draft", "Draft desc", true);
        assertTrue(f.vm.refreshBot());
        f.repo.gets.get(1).fail(MyBotsRepository.Failure.offline(false));
        assertNotNull(f.state().getConfirmed());
        assertEquals("My Bot", f.state().getConfirmed().getDisplayName());
        assertEquals("Draft", f.state().getProfileDraft().getDisplayName());
        assertNotNull(f.state().getDetailError());
        assertFalse(f.state().isLoadingDetail());
    }

    @Test public void pendingMutationSerializesActionsAndDisablesDoubleTap() {
        Fixture f = loadedDetail();
        f.vm.setProfileDraft("Renamed", "Desc", true);
        assertTrue(f.vm.saveProfile());
        assertEquals(Mutation.UPDATE_PROFILE, f.state().getPendingMutation());
        assertEquals(BOT_A, f.state().getPendingBotId());
        assertTrue(f.state().isMutating());
        assertFalse(f.vm.saveProfile());
        assertFalse(f.vm.saveCommands());
        assertFalse(f.vm.saveDelivery());
        assertFalse(f.vm.rotateToken(BOT_A));
        assertFalse(f.vm.revokeToken(BOT_A));
        assertFalse(f.vm.deleteBot(BOT_A));
        assertEquals(1, f.repo.updates.size());
        assertTrue(f.repo.commandCalls.isEmpty());
        assertTrue(f.repo.rotates.isEmpty());
        assertTrue(f.repo.revokes.isEmpty());
        assertTrue(f.repo.deletes.isEmpty());
        f.repo.updates.get(0).success(botAWith("Renamed", "Desc", true, polling()));
        assertNull(f.state().getPendingMutation());
        assertTrue(f.vm.saveProfile());
        assertEquals(2, f.repo.updates.size());
    }

    @Test public void commandsValidationIsAtomicWithFieldPathsAndNoPartialSave() {
        Fixture f = loadedDetail();
        List<Row> invalid = List.of(
                new Row("help", "Help", null),
                new Row("help", "Duplicate", null),
                new Row("ok", "", null));
        assertTrue(f.vm.setCommandsDraft(invalid));
        assertFalse(f.vm.saveCommands());
        assertTrue(f.repo.commandCalls.isEmpty());
        MyBotsViewModel.State state = f.state();
        assertNotNull(state.getCommandErrors());
        assertTrue(state.getCommandErrors().stream().anyMatch(e ->
                "commands[1].command".equals(e.getField()) && "duplicate".equals(e.getCode())));
        assertTrue(state.getCommandErrors().stream().anyMatch(e ->
                "commands[2].description".equals(e.getField()) && "required".equals(e.getCode())));
        assertEquals(3, state.getCommandsDraft().size());
        assertEquals(1, state.getConfirmed().getCommands().size());
        assertEquals("help", state.getConfirmed().getCommands().get(0).getCommand());
    }

    @Test public void commandsSaveSendsOrdered100UnicodeAndUpdatesAuthoritativeMetadata() {
        Fixture f = loadedDetail();
        String emoji = new String(Character.toChars(0x1F600)).repeat(256);
        String suffix = new String(Character.toChars(0x1F601)).repeat(128);
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            rows.add(new Row(String.format(Locale.ROOT, "c%02d", i), emoji, suffix));
        }
        assertTrue(f.vm.setCommandsDraft(rows));
        long revision = f.state().getMetadataRevision();
        assertTrue(f.vm.saveCommands());
        CommandsCall call = f.repo.commandCalls.get(0);
        assertEquals(BOT_A, call.botId);
        assertEquals(100, call.request.getCommands().size());
        for (int i = 0; i < 100; i++) {
            assertEquals(String.format(Locale.ROOT, "c%02d", i),
                    call.request.getCommands().get(i).getCommand());
            assertEquals(emoji, call.request.getCommands().get(i).getDescription());
            assertEquals(suffix, call.request.getCommands().get(i).getUsageSuffix());
        }
        CommandsDto response = new CommandsDto(
                List.of(new CommandDto("new", "New", "/new@my_test_bot")), 9L);
        call.success(response);
        assertEquals(Long.valueOf(9), f.state().getConfirmed().getMetadataVersion());
        assertEquals(1, f.state().getConfirmed().getCommands().size());
        assertEquals("new", f.state().getCommandsDraft().get(0).getCommand());
        assertNull(f.state().getCommandErrors());
        assertNull(f.state().getMutationError());
        assertEquals(revision + 1, f.state().getMetadataRevision());
        assertEquals(BOT_A, f.state().getMetadataChangedBotId());
    }

    @Test public void emptyCommandListIsValidAndSavesZeroCommands() {
        Fixture f = loadedDetail();
        assertTrue(f.vm.setCommandsDraft(List.of()));
        assertTrue(f.vm.saveCommands());
        CommandsCall call = f.repo.commandCalls.get(0);
        assertTrue(call.request.getCommands().isEmpty());
        call.success(new CommandsDto(List.of(), 5L));
        assertTrue(f.state().getConfirmed().getCommands().isEmpty());
        assertTrue(f.state().getCommandsDraft().isEmpty());
        assertEquals(Long.valueOf(5), f.state().getConfirmed().getMetadataVersion());
    }

    @Test public void firstWebhookRequiresReplaceAndPollingUsesSingleDeleteCall() {
        Fixture f = loadedDetail();
        f.vm.setDeliveryDraft(new DeliveryDraft(
                MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL, MyBotsViewModel.SECRET_ACTION_KEEP, false));
        assertFalse(f.vm.saveDelivery());
        assertTrue(f.repo.putWebhooks.isEmpty());
        assertEquals("secretAction", f.state().getMutationError().getField());

        f.vm.setDeliveryDraft(new DeliveryDraft(
                MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL, MyBotsViewModel.SECRET_ACTION_REPLACE, false));
        assertTrue(f.vm.saveDelivery("valid_secret_1"));
        PutWebhookCall put = f.repo.putWebhooks.get(0);
        assertEquals(WEBHOOK_URL, put.request.getUrl());
        assertEquals("REPLACE", put.request.getSecretAction());
        assertEquals("valid_secret_1", put.request.getSecretToken());
        put.success(webhookDelivery(true));
        assertEquals("WEBHOOK", f.state().getConfirmed().getDelivery().getMode());
        assertEquals("KEEP", f.state().getDeliveryDraft().getSecretAction());
        assertEquals(WEBHOOK_URL, f.state().getDeliveryDraft().getUrl());
        assertFalse(f.state().getDeliveryDraft().isDropPendingUpdates());

        f.vm.setDeliveryDraft(new DeliveryDraft(
                MyBotsViewModel.MODE_POLLING, null, MyBotsViewModel.SECRET_ACTION_CLEAR, true));
        assertTrue(f.vm.saveDelivery());
        assertEquals(1, f.repo.deleteWebhooks.size());
        assertTrue(f.repo.deleteWebhooks.get(0).dropPendingUpdates);
        assertEquals(1, f.repo.putWebhooks.size());
        f.repo.deleteWebhooks.get(0).success(pollingDelivery());
        assertEquals("POLLING", f.state().getConfirmed().getDelivery().getMode());
        assertEquals("POLLING", f.state().getDeliveryDraft().getMode());
        assertFalse(f.state().getDeliveryDraft().isDropPendingUpdates());
    }

    @Test public void deliveryDraftFailurePreservesNonSecretDraftAndNeverAutoRetries() {
        Fixture f = loadedDetail();
        assertTrue(f.vm.setDeliveryDraft(new DeliveryDraft(
                MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL,
                MyBotsViewModel.SECRET_ACTION_REPLACE, false)));
        assertTrue(f.vm.saveDelivery("secret_token_1"));
        PutWebhookCall call = f.repo.putWebhooks.get(0);
        call.fail(MyBotsRepository.Failure.offline(true));
        assertNull("failed save clears request secret", call.request.getSecretToken());
        assertTrue(f.state().isMutationUncertain());
        assertEquals(BOT_A, f.state().getUncertainBotId());
        assertEquals("WEBHOOK", f.state().getDeliveryDraft().getMode());
        assertEquals(WEBHOOK_URL, f.state().getDeliveryDraft().getUrl());
        assertEquals("REPLACE", f.state().getDeliveryDraft().getSecretAction());
        assertEquals("POLLING", f.state().getConfirmed().getDelivery().getMode());
        assertEquals("no automatic retry", 1, f.repo.putWebhooks.size());

        assertFalse("uncertain secret mutation needs explicit reconcile",
                f.vm.saveDelivery("secret_token_2"));
        assertEquals(1, f.repo.putWebhooks.size());

        assertTrue(f.vm.refreshBot());
        f.repo.gets.get(1).success(botA());
        assertFalse(f.state().isMutationUncertain());
        assertTrue(f.vm.saveDelivery("secret_token_2"));
        assertEquals(2, f.repo.putWebhooks.size());
    }

    @Test public void newerDeliveryGenerationWinsOverStaleStatusResponse() {
        Fixture f = loadedDetail();
        assertTrue(f.vm.refreshDelivery());
        DeliveryCall first = f.repo.deliveries.get(0);
        assertTrue(f.vm.refreshDelivery());
        DeliveryCall second = f.repo.deliveries.get(1);
        assertTrue(first.cancelled);
        first.success(webhookDelivery(true));
        assertEquals("POLLING", f.state().getConfirmed().getDelivery().getMode());
        second.success(webhookDelivery(true));
        assertEquals("WEBHOOK", f.state().getConfirmed().getDelivery().getMode());
        assertEquals("https://bot.example.com/hook",
                f.state().getConfirmed().getDelivery().getUrl());
    }

    @Test public void mutationSuccessInvalidatesOlderDeliveryGetCallback() {
        Fixture f = loadedDetail();
        assertTrue(f.vm.refreshDelivery());
        DeliveryCall oldDelivery = f.repo.deliveries.get(0);
        f.vm.setProfileDraft("Renamed", "Desc", true);
        assertTrue(f.vm.saveProfile());
        assertTrue(oldDelivery.cancelled);
        f.repo.updates.get(0).success(botAWith("Renamed", "Desc", true, polling()));
        oldDelivery.success(webhookDelivery(true));
        assertEquals("POLLING", f.state().getConfirmed().getDelivery().getMode());
        assertEquals("Renamed", f.state().getConfirmed().getDisplayName());
    }

    @Test public void createSuccessDeliversFreshCredentialOnceAndNeverStoresTokenInState() {
        Fixture f = new Fixture(Runnable::run);
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(), null));
        final String[] token = new String[1];
        final String[] deliveredBot = new String[1];
        final String[] deliveredOperation = new String[1];
        final int[] deliveries = {0};
        f.vm.setCredentialListener((botId, operationId, credential) -> {
            deliveries[0]++;
            deliveredBot[0] = botId;
            deliveredOperation[0] = operationId;
            token[0] = credential.takeToken();
            assertNull(credential.takeToken());
        });
        assertTrue(f.vm.createBot("new_test_bot", "New Bot", "Desc"));
        CreateCall call = f.repo.creates.get(0);
        assertNotNull(call.idempotencyKey);
        assertFalse(call.idempotencyKey.isBlank());
        OwnerBotDto created = bot(NEW_BOT_ID, "new_test_bot", "New Bot", "Desc",
                true, List.of(), true, 1L, polling());
        FreshBotCredentialDto credential = new FreshBotCredentialDto(created, "nxb_secret_once", 1L);
        call.success(credential);
        assertEquals(1, deliveries[0]);
        assertEquals("nxb_secret_once", token[0]);
        assertEquals(NEW_BOT_ID, deliveredBot[0]);
        assertEquals(call.idempotencyKey, deliveredOperation[0]);
        assertTrue(credential.isConsumed());
        assertTrue(f.state().getBots().stream().anyMatch(b -> NEW_BOT_ID.equals(b.getId())));
        assertFalse(f.state().toString().contains("nxb_secret_once"));
        assertEquals(NEW_BOT_ID, f.state().getMetadataChangedBotId());

        Fixture g = new Fixture(Runnable::run);
        g.repo.lists.get(0).success(new OwnerBotPageDto(List.of(), null));
        g.vm.setCredentialListener((botId, operationId, cred) -> {
            throw new RuntimeException("listener failure");
        });
        assertTrue(g.vm.createBot("other_test_bot", "Other", null));
        OwnerBotDto other = bot(NEW_BOT_ID, "other_test_bot", "Other", null,
                true, List.of(), true, 1L, polling());
        FreshBotCredentialDto otherCredential = new FreshBotCredentialDto(other, "other_token", 1L);
        g.repo.creates.get(0).success(otherCredential);
        assertTrue("token must be consumed when listener throws", otherCredential.isConsumed());
        assertFalse(g.state().toString().contains("other_token"));
    }

    @Test public void uncertainCreateKeepsOperationKeyBlocksDuplicateAndReconcilesFromList() {
        Fixture f = new Fixture(Runnable::run);
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(), null));
        assertTrue(f.vm.createBot("new_test_bot", "New Bot", "Desc"));
        CreateCall create = f.repo.creates.get(0);
        String operationId = create.idempotencyKey;
        create.fail(MyBotsRepository.Failure.offline(true));
        assertTrue(f.state().isCreateUncertain());
        assertTrue(f.state().isMutationUncertain());
        assertEquals(operationId, f.state().getCreateOperationId());
        assertEquals("new_test_bot", f.state().getCreateUsername());
        assertEquals(1, f.repo.creates.size());
        assertFalse(f.vm.createBot("new_test_bot", "New Bot", "Desc"));
        assertEquals("duplicate create blocked while uncertain", 1, f.repo.creates.size());

        f.vm.refreshList();
        f.repo.lists.get(1).success(new OwnerBotPageDto(List.of(botA()), null));
        assertTrue(f.state().isCreateUncertain());

        f.vm.refreshList();
        OwnerBotDto created = bot(NEW_BOT_ID, "new_test_bot", "New Bot", "Desc",
                true, List.of(), true, 1L, polling());
        f.repo.lists.get(2).success(new OwnerBotPageDto(List.of(created), null));
        assertFalse(f.state().isCreateUncertain());
        assertNull(f.state().getCreateOperationId());
        assertFalse(f.state().isMutationUncertain());
        assertEquals("module never auto-retried create", 1, f.repo.creates.size());
    }

    @Test public void rotateUncertainRequiresReconcileAndNeverAutoRetries() {
        Fixture f = loadedDetail();
        final String[] token = new String[1];
        f.vm.setCredentialListener((botId, operationId, credential) ->
                token[0] = credential.takeToken());
        assertTrue(f.vm.rotateToken(BOT_A));
        RotateCall first = f.repo.rotates.get(0);
        assertNotNull(first.idempotencyKey);
        first.fail(MyBotsRepository.Failure.offline(true));
        assertTrue(f.state().isMutationUncertain());
        assertEquals(BOT_A, f.state().getUncertainBotId());
        assertEquals(first.idempotencyKey, f.state().getUncertainOperationId());
        assertEquals(1, f.repo.rotates.size());
        assertFalse("uncertain rotate blocked until explicit reconcile",
                f.vm.rotateToken(BOT_A));
        assertEquals(1, f.repo.rotates.size());

        assertTrue(f.vm.refreshBot());
        f.repo.gets.get(1).success(botA());
        assertFalse(f.state().isMutationUncertain());
        assertTrue(f.vm.rotateToken(BOT_A));
        RotateCall second = f.repo.rotates.get(1);
        assertNotEquals("new explicit rotate uses a new operation", first.idempotencyKey,
                second.idempotencyKey);
        FreshBotCredentialDto credential = new FreshBotCredentialDto(
                bot(BOT_A, "my_test_bot", "My Bot", "Desc", true,
                        List.of(new CommandDto("help", "Help", "/help@my_test_bot [topic]")),
                        true, 7L, polling()),
                "rotated_token", 7L);
        second.success(credential);
        assertEquals("rotated_token", token[0]);
        assertTrue(credential.isConsumed());
        assertEquals(Long.valueOf(7), f.state().getConfirmed().getCredentialGeneration());
    }

    @Test public void revokeAndDeleteUpdateConfirmedListAndMetadata() {
        Fixture f = loadedDetail();
        f.vm.setProfileDraft("Draft", "Draft desc", true);
        long revision = f.state().getMetadataRevision();
        assertTrue(f.vm.revokeToken(BOT_A));
        RevokeCall revoke = f.repo.revokes.get(0);
        OwnerBotDto revoked = bot(BOT_A, "my_test_bot", "My Bot", "Desc", true,
                List.of(new CommandDto("help", "Help", "/help@my_test_bot [topic]")),
                false, 5L, polling());
        revoke.success(revoked);
        assertFalse(f.state().getConfirmed().isCredentialActive());
        assertEquals("Draft", f.state().getProfileDraft().getDisplayName());
        assertEquals(revision + 1, f.state().getMetadataRevision());
        assertEquals(BOT_A, f.state().getMetadataChangedBotId());

        assertTrue(f.vm.deleteBot(BOT_A));
        DeleteCall delete = f.repo.deletes.get(0);
        assertEquals(BOT_A, delete.botId);
        delete.success();
        assertNull(f.state().getSelectedBotId());
        assertNull(f.state().getConfirmed());
        assertTrue(f.state().getBots().isEmpty());
        assertEquals(revision + 2, f.state().getMetadataRevision());
        assertEquals(BOT_A, f.state().getMetadataChangedBotId());
    }

    @Test public void queuedCallbacksCannotPublishAfterSessionBotChangeOrClear() {
        Queue queue = new Queue();
        Fixture f = new Fixture(queue);
        queue.drain();
        ListCall list = f.repo.lists.get(0);
        list.success(new OwnerBotPageDto(List.of(botA(), botB()), null));
        f.session.change(2L, true);
        queue.drain();
        assertEquals(2L, f.state().getSessionEpoch());
        assertTrue(f.state().getBots().isEmpty());
        assertTrue(list.cancelled);

        Fixture g = new Fixture(queue);
        queue.drain();
        g.repo.lists.get(0).success(new OwnerBotPageDto(List.of(botA(), botB()), null));
        queue.drain();
        assertTrue(g.vm.selectBot(BOT_A));
        queue.drain();
        GetCall oldGet = g.repo.gets.get(0);
        oldGet.success(botA());
        assertTrue(g.vm.selectBot(BOT_B));
        queue.drain();
        assertNull(g.state().getConfirmed());
        assertEquals(BOT_B, g.state().getSelectedBotId());
        assertTrue(oldGet.cancelled);

        Fixture h = new Fixture(queue);
        queue.drain();
        assertTrue(h.vm.selectBot(BOT_A));
        queue.drain();
        GetCall get = h.repo.gets.get(0);
        get.success(botA());
        h.vm.onCleared();
        get.fail(MyBotsRepository.Failure.offline(false));
        queue.drain();
        assertNull(h.vm.getCurrentState().getConfirmed());
        assertTrue(get.cancelled);
        assertTrue(h.session.unsubscribed);
    }

    @Test public void backgroundClearsListenerCancelsSecretMutationAndPreservesNonSecretDraft() {
        Fixture f = loadedDetail();
        f.vm.setCredentialListener((botId, operationId, credential) -> {
            throw new AssertionError("receipt listener must be cleared on background");
        });
        f.vm.setDeliveryDraft(new DeliveryDraft(
                MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL,
                MyBotsViewModel.SECRET_ACTION_REPLACE, false));
        assertTrue(f.vm.saveDelivery("secret_bg"));
        PutWebhookCall call = f.repo.putWebhooks.get(0);
        assertTrue(f.state().isMutating());
        f.vm.onHostBackground();
        assertFalse(f.state().isForeground());
        assertTrue(call.cancelled);
        assertNull(call.request.getSecretToken());
        assertNull(f.state().getPendingMutation());
        assertTrue(f.state().isMutationUncertain());
        assertEquals(BOT_A, f.state().getUncertainBotId());
        assertEquals("WEBHOOK", f.state().getDeliveryDraft().getMode());
        assertEquals(WEBHOOK_URL, f.state().getDeliveryDraft().getUrl());
        call.success(webhookDelivery(true));
        assertEquals("POLLING", f.state().getConfirmed().getDelivery().getMode());
        f.vm.onHostForeground();
        assertTrue(f.state().isForeground());
    }

    @Test public void backgroundDropsQueuedFreshCredentialWithoutDelivery() {
        Queue queue = new Queue();
        Fixture f = new Fixture(queue);
        queue.drain();
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(), null));
        queue.drain();
        f.vm.setCredentialListener((botId, operationId, credential) -> {
            throw new AssertionError("background receipt must not be delivered");
        });
        assertTrue(f.vm.createBot("bg_test_bot", "BG Bot", null));
        OwnerBotDto created = bot(NEW_BOT_ID, "bg_test_bot", "BG Bot", null,
                true, List.of(), true, 1L, polling());
        FreshBotCredentialDto credential = new FreshBotCredentialDto(created, "bg_token", 1L);
        f.repo.creates.get(0).success(credential);
        f.vm.onHostBackground();
        queue.drain();
        assertTrue(credential.isConsumed());
    }

    // ---------------------------------------------------------------- fixtures

    private static Fixture loadedDetail() {
        Fixture f = new Fixture(Runnable::run);
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(botA()), null));
        assertTrue(f.vm.selectBot(BOT_A));
        f.repo.gets.get(0).success(botA());
        return f;
    }

    private static OwnerBotDto botA() {
        return bot(BOT_A, "my_test_bot", "My Bot", "Desc", true,
                List.of(new CommandDto("help", "Help", "/help@my_test_bot [topic]")),
                true, 2L, polling());
    }

    private static OwnerBotDto botAWith(String displayName, String description, boolean enabled,
                                        DeliveryDto delivery) {
        return bot(BOT_A, "my_test_bot", displayName, description, enabled,
                List.of(new CommandDto("help", "Help", "/help@my_test_bot [topic]")),
                true, 2L, delivery);
    }

    private static OwnerBotDto botB() {
        return bot(BOT_B, "other_bot", "Other Bot", "Desc B", true,
                List.of(new CommandDto("ping", "Ping", "/ping@other_bot")),
                true, 3L, polling());
    }

    private static OwnerBotDto bot(String id, String username, String displayName,
                                   String description, boolean enabled, List<CommandDto> commands,
                                   boolean credentialActive, long credentialGeneration,
                                   DeliveryDto delivery) {
        return new OwnerBotDto(id, username, displayName, description, enabled, commands,
                3L, credentialActive, credentialGeneration, "2026-12-23T00:00:00Z", delivery);
    }

    private static DeliveryDto polling() {
        return new DeliveryDto("POLLING", null, false, 0L, 0L, null, null, null, null, 0L);
    }

    private static DeliveryDto pollingDelivery() {
        return polling();
    }

    private static DeliveryDto webhookDelivery(boolean secretConfigured) {
        return new DeliveryDto("WEBHOOK", WEBHOOK_URL, secretConfigured, 2L, 1L,
                "2026-12-22T10:00:00Z", null, null, null, 5L);
    }

    private static final class Fixture {
        final FakeRepository repo = new FakeRepository();
        final FakeSession session = new FakeSession();
        final MyBotsViewModel vm;

        Fixture(Executor executor) { vm = new MyBotsViewModel(repo, session, executor); }

        MyBotsViewModel.State state() { return vm.getUiState().getValue(); }
    }

    private static final class Queue implements Executor {
        final List<Runnable> actions = new ArrayList<>();
        public void execute(Runnable action) { actions.add(action); }
        void drain() { while (!actions.isEmpty()) actions.remove(0).run(); }
    }

    private static final class FakeSession implements MyBotsViewModel.SessionSource {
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

    private abstract static class FakeCall implements MyBotsRepository.Cancellable {
        boolean cancelled;
        public void cancel() { cancelled = true; }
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

    private static final class FakeRepository implements MyBotsRepository {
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

        int total() {
            return lists.size() + creates.size() + gets.size() + updates.size()
                    + commandCalls.size() + rotates.size() + revokes.size() + deletes.size()
                    + putWebhooks.size() + deleteWebhooks.size() + deliveries.size();
        }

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
}
