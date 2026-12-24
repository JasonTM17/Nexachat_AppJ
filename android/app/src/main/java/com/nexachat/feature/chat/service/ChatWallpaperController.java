package com.nexachat.feature.chat.service;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.WallpaperState;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
/** Owns wallpaper state and sync. Subscriptions share the chat ViewModel's lifetime. */
public final class ChatWallpaperController {
    private final String conversationId;
    private final ConversationRepository conversationRepository;
    @Nullable private final SettingsRepository settingsRepository;
    private final CompositeDisposable disposables;
    private final MutableLiveData<WallpaperState> wallpaperState =
            new MutableLiveData<>(new WallpaperState());

    public ChatWallpaperController(String conversationId, ConversationRepository conversationRepository,
                            @Nullable SettingsRepository settingsRepository, CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.conversationRepository = conversationRepository;
        this.settingsRepository = settingsRepository;
        this.disposables = disposables;
    }

    public LiveData<WallpaperState> state() {
        return wallpaperState;
    }

    /** Selects a synced preset wallpaper (R3), clearing any device-local photo override. */
    public void setWallpaperPreset(@Nullable String key, int dim) {
        if (conversationId.isBlank()) return;
        String normalized = key == null || key.isBlank() ? null : key.trim();
        if (normalized == null) {
            resetWallpaper();
            return;
        }
        if (settingsRepository != null) {
            settingsRepository.clearLocalConversationWallpaper(conversationId);
        }
        int clamped = Math.max(0, Math.min(80, dim));
        WallpaperState current = currentWallpaperState();
        wallpaperState.setValue(new WallpaperState(
                normalized, clamped, null, 0L, true, null));
        disposables.add(conversationRepository.setWallpaper(conversationId, normalized, clamped)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?>) {
                                wallpaperState.setValue(new WallpaperState(
                                        normalized, clamped, null, 0L, false, null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                wallpaperState.setValue(current
                                        .withBusy(false)
                                        .withError(failure.getError()));
                            }
                        },
                        error -> wallpaperState.setValue(current
                                .withBusy(false)
                                .withError(new ApiError.Network(error.getMessage())))));
    }

    /** Adjusts the scrim dim on whichever wallpaper mode (synced photo/preset or legacy local) is active. */
    public void setWallpaperDim(int dim) {
        if (conversationId.isBlank()) return;
        int clamped = Math.max(0, Math.min(80, dim));
        WallpaperState current = currentWallpaperState();
        if (current.hasLocalPhoto() && settingsRepository != null && current.getPresetKey() == null) {
            settingsRepository.setLocalConversationWallpaperDim(conversationId, clamped);
            wallpaperState.setValue(current.withDim(clamped).withError(null));
            return;
        }
        if (current.getPresetKey() != null) {
            setWallpaperPreset(current.getPresetKey(), clamped);
        }
    }

    /** Uploads a shared custom gallery wallpaper photo for this conversation (V66). */
    public void setCustomWallpaperUri(@NonNull Uri uri) {
        if (conversationId.isBlank()) return;
        if (settingsRepository != null) {
            settingsRepository.clearLocalConversationWallpaper(conversationId);
        }
        WallpaperState current = currentWallpaperState();
        int initialDim = Math.max(20, current.getDim());
        wallpaperState.setValue(current.withBusy(true).withError(null));
        disposables.add(conversationRepository
                .uploadWallpaperPhoto(conversationId, uri, initialDim)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?> success) {
                                com.nexachat.core.network.dto.WallpaperResponse uploaded =
                                        (com.nexachat.core.network.dto.WallpaperResponse) success.getValue();
                                wallpaperState.setValue(new WallpaperState(
                                        uploaded.getWallpaperKey(),
                                        uploaded.getWallpaperDim(),
                                        null,
                                        0L,
                                        false,
                                        null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                wallpaperState.setValue(current
                                        .withBusy(false)
                                        .withError(failure.getError()));
                            }
                        },
                        error -> wallpaperState.setValue(current
                                .withBusy(false)
                                .withError(new ApiError.Network(error.getMessage())))));
    }

    /** Resets shared conversation wallpaper and any legacy local photo back to the default theme. */
    public void resetWallpaper() {
        if (conversationId.isBlank()) return;
        if (settingsRepository != null) {
            settingsRepository.clearLocalConversationWallpaper(conversationId);
        }
        WallpaperState current = currentWallpaperState();
        wallpaperState.setValue(new WallpaperState(null, 0, null, 0L, true, null));
        disposables.add(conversationRepository.clearWallpaper(conversationId)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?>) {
                                wallpaperState.setValue(new WallpaperState(
                                        null, 0, null, 0L, false, null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                wallpaperState.setValue(current
                                        .withBusy(false)
                                        .withError(failure.getError()));
                            }
                        },
                        error -> wallpaperState.setValue(current
                                .withBusy(false)
                                .withError(new ApiError.Network(error.getMessage())))));
    }

    public void sync(@Nullable String syncedKey, int syncedDim) {
        WallpaperState existing = currentWallpaperState();
        boolean busy = existing.isBusy();
        ApiError error = existing.getError();
        if (syncedKey != null && !syncedKey.isBlank()) {
            wallpaperState.setValue(new WallpaperState(
                    syncedKey, syncedDim, null, 0L, busy, error));
            return;
        }
        SettingsRepository.LocalConversationWallpaper local =
                settingsRepository == null || conversationId.isBlank()
                        ? null
                        : settingsRepository.getLocalConversationWallpaper(conversationId);
        String localPath = local == null ? null : local.file().getAbsolutePath();
        long localModified = local == null ? 0L : local.file().lastModified();
        int effectiveDim = local != null ? local.dim() : syncedDim;
        wallpaperState.setValue(new WallpaperState(
                null, effectiveDim, localPath, localModified, busy, error));
    }

    @NonNull
    private WallpaperState currentWallpaperState() {
        WallpaperState value = wallpaperState.getValue();
        return value == null ? new WallpaperState() : value;
    }
}
