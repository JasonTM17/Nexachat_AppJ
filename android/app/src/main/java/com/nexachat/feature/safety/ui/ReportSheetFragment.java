package com.nexachat.feature.safety.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.databinding.SheetReportBinding;
import com.nexachat.feature.notes.repository.NotesRepository;
import com.nexachat.feature.ui.model.ImeInsets;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.inject.Inject;
import com.nexachat.feature.safety.model.ReportReason;
import com.nexachat.feature.safety.model.SafetyApiException;
import com.nexachat.feature.safety.repository.SafetyRepository;
/**
 * Abuse-report sheet shared by message, user, and conversation targets: the
 * caller picks a reason chip, optionally adds details, and submits. On success
 * the host shows a confirmation snackbar through {@link Host#onReportSent()}.
 */
@AndroidEntryPoint
public final class ReportSheetFragment extends NexaBottomSheetFragment {

    public static final String TAG = "report_sheet";
    public static final String RESULT_NOTE_REPORTED = "note_report_sent";

    private static final String ARG_TARGET_TYPE = "targetType";
    private static final String ARG_TARGET_ID = "targetId";
    private static final String ARG_SNAPSHOT = "snapshot";
    private static final String ARG_NOTE_EPOCH = "noteEpoch";
    private static final String ARG_NOTE_VERSION = "noteVersion";

    /** Notified after the report is accepted so the host can acknowledge it. */
    public interface Host {
        void onReportSent();
    }

    @Inject public SafetyRepository safetyRepository;
    @Inject public NotesRepository notesRepository;

    private final CompositeDisposable disposables = new CompositeDisposable();
    private SheetReportBinding binding;
    private Map<Integer, ReportReason> reasonByChipId;
    private boolean noteReportStale;
    private boolean submitting;

    @NonNull
    public static ReportSheetFragment forMessage(@NonNull String messageId, @Nullable String snapshot) {
        return newInstance("MESSAGE", messageId, snapshot);
    }

    @NonNull
    public static ReportSheetFragment forUser(@NonNull String userId) {
        return newInstance("USER", userId, null);
    }

    @NonNull
    public static ReportSheetFragment forConversation(@NonNull String conversationId) {
        return newInstance("CONVERSATION", conversationId, null);
    }

    /** A public feed post; the snapshot is the server's copy of the body. */
    @NonNull
    public static ReportSheetFragment forPost(@NonNull String postId, @Nullable String snapshot) {
        return newInstance("POST", postId, snapshot);
    }

    /** A public feed comment; the snapshot is the server's copy of the body. */
    @NonNull
    public static ReportSheetFragment forComment(
            @NonNull String commentId, @Nullable String snapshot) {
        return newInstance("COMMENT", commentId, snapshot);
    }

    @NonNull
    public static ReportSheetFragment forNote(@NonNull String noteId, @NonNull String version, long epoch) {
        ReportSheetFragment sheet = newInstance("NOTE", noteId, null);
        sheet.requireArguments().putLong(ARG_NOTE_EPOCH, epoch);
        sheet.requireArguments().putString(ARG_NOTE_VERSION, version);
        return sheet;
    }

    @NonNull
    private static ReportSheetFragment newInstance(
            @NonNull String targetType, @NonNull String targetId, @Nullable String snapshot) {
        ReportSheetFragment sheet = new ReportSheetFragment();
        Bundle args = new Bundle();
        args.putString(ARG_TARGET_TYPE, targetType);
        args.putString(ARG_TARGET_ID, targetId);
        if (snapshot != null) {
            args.putString(ARG_SNAPSHOT, snapshot);
        }
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetReportBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (isNote()) {
            binding.reportTitle.setText(R.string.notes_report);
        }
        ViewCompat.setAccessibilityHeading(binding.reportTitle, true);
        reasonByChipId = new LinkedHashMap<>();
        reasonByChipId.put(R.id.reasonSpam, ReportReason.SPAM);
        reasonByChipId.put(R.id.reasonHarassment, ReportReason.HARASSMENT);
        reasonByChipId.put(R.id.reasonViolence, ReportReason.VIOLENCE);
        reasonByChipId.put(R.id.reasonSexual, ReportReason.SEXUAL);
        reasonByChipId.put(R.id.reasonScam, ReportReason.SCAM);
        reasonByChipId.put(R.id.reasonOther, ReportReason.OTHER);
        binding.reportReasons.setOnCheckedStateChangeListener(
                (group, checkedIds) -> refreshSubmitEnabled());
        binding.reportSubmit.setOnClickListener(ignored -> submit());
        // SOFT_INPUT_ADJUST_RESIZE already lifts the window above the keyboard; adding ime()
        // padding on top double-lifts and squeezes the reason chips and details field.
        ImeInsets.applySystemBarBottomPadding(binding.getRoot());
        refreshSubmitEnabled();
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);
        // Restored chip selection arrives after onViewCreated; re-sync the button.
        refreshSubmitEnabled();
    }

    /** Submit stays disabled while a submission is in flight, even if the reason changes. */
    public static boolean submitEnabled(boolean submitting, boolean stale, boolean hasReason) {
        return !submitting && !stale && hasReason;
    }

    private void refreshSubmitEnabled() {
        if (binding == null) {
            return;
        }
        binding.reportSubmit.setEnabled(submitEnabled(
                submitting, noteReportStale, !binding.reportReasons.getCheckedChipIds().isEmpty()));
    }

    private void submit() {
        int checkedId = binding.reportReasons.getCheckedChipId();
        ReportReason reason = reasonByChipId.get(checkedId);
        Bundle args = getArguments();
        if (reason == null || args == null || noteReportStale || submitting) {
            return;
        }
        submitting = true;
        refreshSubmitEnabled();
        CharSequence raw = binding.reportDetailsInput.getText();
        String details = raw == null ? null : raw.toString();
        String targetId = args.getString(ARG_TARGET_ID, "");
        boolean note = isNote();
        var submission = note
                ? notesRepository.report(args.getLong(ARG_NOTE_EPOCH, -1), targetId,
                        args.getString(ARG_NOTE_VERSION, ""), reason, details)
                : safetyRepository.report(args.getString(ARG_TARGET_TYPE, ""), targetId, reason, details,
                        args.getString(ARG_SNAPSHOT));
        disposables.add(submission
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        () -> {
                            if (note) {
                                getParentFragmentManager().setFragmentResult(
                                        RESULT_NOTE_REPORTED, Bundle.EMPTY);
                            } else {
                                notifySent();
                            }
                            dismissAllowingStateLoss();
                        },
                        error -> {
                            if (binding == null) {
                                return;
                            }
                            submitting = false;
                            int message = R.string.report_error_snackbar;
                            if (error instanceof SafetyApiException api) {
                                if (api.isRateLimited()) {
                                    message = R.string.report_rate_limited;
                                } else if (note && api.getStatus() == 404) {
                                    message = R.string.notes_unavailable;
                                    noteReportStale = true;
                                } else if (note && "NOTE_CONFLICT".equals(api.getCode())) {
                                    message = R.string.notes_report_changed;
                                    noteReportStale = true;
                                }
                            }
                            refreshSubmitEnabled();
                            Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT).show();
                        }));
    }

    private boolean isNote() {
        return getArguments() != null && "NOTE".equals(getArguments().getString(ARG_TARGET_TYPE));
    }

    private void notifySent() {
        Fragment parent = getParentFragment();
        if (parent instanceof Host host) {
            host.onReportSent();
            return;
        }
        if (getActivity() instanceof Host host) {
            host.onReportSent();
        }
    }

    @Override
    public void onDestroyView() {
        // Clearing the subscription cancels an in-flight report; release the
        // in-flight lock so a recreated view (rotation) can submit again.
        submitting = false;
        disposables.clear();
        binding = null;
        reasonByChipId = null;
        super.onDestroyView();
    }
}
