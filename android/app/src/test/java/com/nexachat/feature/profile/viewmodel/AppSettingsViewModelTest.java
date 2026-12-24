package com.nexachat.feature.profile.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.data.model.ThemeMode;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import org.junit.Rule;
import org.junit.Test;
public final class AppSettingsViewModelTest {

    @Rule public final InstantTaskExecutorRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    @Test
    public void mirrorsThemeModeFromRepositoryAndPersistsSelection() {
        SettingsRepository repository = mockSettingsRepository();

        BehaviorProcessor<ThemeMode> theme = BehaviorProcessor.createDefault(ThemeMode.SYSTEM);
        when(repository.getThemeMode()).thenReturn(theme);

        AppSettingsViewModel viewModel = new AppSettingsViewModel(repository);
        assertEquals(ThemeMode.SYSTEM, viewModel.getThemeMode().getValue());

        theme.onNext(ThemeMode.DARK);
        assertEquals(ThemeMode.DARK, viewModel.getThemeMode().getValue());

        viewModel.setThemeMode(ThemeMode.LIGHT);
        verify(repository).setThemeMode(ThemeMode.LIGHT);
    }

    @Test
    public void mirrorsChatColorFromRepositoryAndPersistsSelection() {
        SettingsRepository repository = mockSettingsRepository();
        BehaviorProcessor<ChatColor> color = BehaviorProcessor.createDefault(ChatColor.PLUM);
        when(repository.getChatColor()).thenReturn(color);

        AppSettingsViewModel viewModel = new AppSettingsViewModel(repository);
        assertEquals(ChatColor.PLUM, viewModel.getChatColor().getValue());

        color.onNext(ChatColor.TEAL);
        assertEquals(ChatColor.TEAL, viewModel.getChatColor().getValue());

        viewModel.setChatColor(ChatColor.ROSE);
        verify(repository).setChatColor(ChatColor.ROSE);
    }

    @Test
    public void mirrorsAmoledBlackFromRepositoryAndPersistsSelection() {
        SettingsRepository repository = mockSettingsRepository();
        BehaviorProcessor<Boolean> amoled = BehaviorProcessor.createDefault(false);
        when(repository.getAmoledBlack()).thenReturn(amoled);

        AppSettingsViewModel viewModel = new AppSettingsViewModel(repository);
        assertEquals(false, viewModel.getAmoledBlack().getValue());

        amoled.onNext(true);
        assertEquals(true, viewModel.getAmoledBlack().getValue());

        viewModel.setAmoledBlack(true);
        verify(repository).setAmoledBlack(true);
    }

    @Test
    public void appColorIsSeededBeforeFirstLayoutAndChangesIndependently() {
        SettingsRepository repository = mockSettingsRepository();
        when(repository.currentAppColor()).thenReturn(ChatColor.BLUE);
        when(repository.getAppColor()).thenReturn(BehaviorProcessor.createDefault(ChatColor.BLUE));
        var settings = new AppSettingsViewModel(repository);
        assertEquals(ChatColor.BLUE, settings.getAppColor().getValue());
        settings.setAppColor(ChatColor.TEAL);
        verify(repository).setAppColor(ChatColor.TEAL);
        assertEquals(ChatColor.PLUM, settings.getChatColor().getValue());
    }

    private static SettingsRepository mockSettingsRepository() {
        SettingsRepository repository = mock(SettingsRepository.class);
        when(repository.currentAppColor()).thenReturn(ChatColor.PLUM);
        when(repository.getAppColor()).thenReturn(BehaviorProcessor.createDefault(ChatColor.PLUM));
        when(repository.getThemeMode())
                .thenReturn(BehaviorProcessor.createDefault(ThemeMode.SYSTEM));
        when(repository.getChatColor())
                .thenReturn(BehaviorProcessor.createDefault(ChatColor.PLUM));
        when(repository.getAmoledBlack())
                .thenReturn(BehaviorProcessor.createDefault(false));
        return repository;
    }
}
