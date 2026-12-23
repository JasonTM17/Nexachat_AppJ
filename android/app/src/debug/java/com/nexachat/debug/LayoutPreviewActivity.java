package com.nexachat.debug;

import androidx.appcompat.app.AppCompatActivity;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.Nullable;
import com.nexachat.R;

/**
 * Debug-only renderer for evidence screenshots. Starts under
 * {@code adb shell am start} (the manifest gates it behind the DUMP
 * permission, which only the shell uid holds) with an Intent extra
 * {@code scenario}:
 * <ul>
 *   <li>{@code chat_keyset_changed} — fragment_chat with the changed-keyset
 *       notice visible.</li>
 *   <li>{@code chat_downgrade} — fragment_chat with the downgrade notice.</li>
 *   <li>{@code encryption_verify} — fragment_encryption with the NC1
 *       verification card in the not-yet-verified state.</li>
 *   <li>{@code encryption_verified} — same card after confirmation.</li>
 *   <li>{@code encryption_unavailable} — same card with an unreadable trust
 *       state and the verify action disabled.</li>
 * </ul>
 * Views are inflated standalone; no ViewModel, session or network is touched.
 */
public final class LayoutPreviewActivity extends AppCompatActivity {

    /** Sample NC1 code — shape only, not a real digest. */
    private static final String SAMPLE_CODE =
            "NC1 A1B2 C3D4 E5F6 0123\n4567 89AB CDEF 0A1B\n"
                    + "2C3D 4E5F 6071 8293\nA4B5 C6D7 E8F9 0B1C";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        render();
    }

    private void render() {
        String scenario = getIntent().getStringExtra("scenario");
        if (scenario == null) {
            scenario = "chat_keyset_changed";
        }
        View root = switch (scenario) {
            case "encryption_verify" -> renderEncryption(TrustPreview.NOT_VERIFIED);
            case "encryption_verified" -> renderEncryption(TrustPreview.VERIFIED);
            case "encryption_unavailable" -> renderEncryption(TrustPreview.UNAVAILABLE);
            case "profile" -> renderProfile();
            case "chat_downgrade" -> renderChat(false);
            default -> renderChat(true);
        };
        setContentView(root);
    }

    private View renderProfile() {
        var profile = com.nexachat.databinding.FragmentProfileBinding.inflate(getLayoutInflater());
        String address = "minh.nguyen2026@example.com";
        String name = "Nguyễn Minh";
        profile.profileToolbar.setTitle(R.string.profile_title);
        profile.profileToolbar.setNavigationIcon(null);
        profile.myQrButton.setVisibility(View.VISIBLE);
        profile.profileIdentity.setVisibility(View.VISIBLE);
        profile.profileAvatar.setName(name);
        profile.profileName.setText(name);
        profile.profilePhone.setText(address);
        profile.editProfile.setOnClickListener(v -> {
            var sheet = new com.google.android.material.bottomsheet.BottomSheetDialog(this);
            sheet.setContentView(R.layout.sheet_profile_edit);
            sheet.show();
        });
        profile.getRoot().setFitsSystemWindows(true);
        profile.changePassword.setVisibility(View.GONE);
        profile.starredMessagesRow.setTitle(getString(R.string.starred_messages_title));
        profile.starredMessagesRow.setLeadingIcon(R.drawable.ic_star_outline);
        profile.streakRow.setTitle(getString(R.string.streak_title));
        profile.streakRow.setLeadingIconUntinted(R.drawable.ic_streak_flame);
        profile.notificationRow.setTitle(getString(R.string.settings_notifications));
        profile.notificationRow.setLeadingIcon(R.drawable.ic_notifications);
        profile.recoveryEmailRow.setTitle(getString(R.string.recovery_email_title));
        profile.recoveryEmailRow.setLeadingIcon(R.drawable.ic_email);
        profile.recoveryEmailRow.setTrailingValue(address);
        profile.signInMethodGoogleDivider.setVisibility(View.VISIBLE);
        profile.googleAccountRow.setVisibility(View.VISIBLE);
        profile.googleAccountRow.setTitle(getString(R.string.sign_in_method_google));
        profile.googleAccountRow.setLeadingIconUntinted(R.drawable.ic_google_g);
        profile.googleAccountRow.setShowChevron(false);
        profile.googleAccountRow.setSubtitle(address);
        profile.googleAccountRow.setTrailingValue(getString(R.string.action_unlink_google_short));
        profile.googleAccountRow.setTrailingEmphasis(true);
        profile.signInMethodPhoneRow.setTitle(getString(R.string.sign_in_method_phone));
        profile.signInMethodPhoneRow.setLeadingIcon(R.drawable.ic_call);
        profile.signInMethodPhoneRow.setSubtitle(getString(R.string.action_add));
        return profile.getRoot();
    }

    private View renderChat(boolean changed) {
        View root = LayoutInflater.from(this)
                .inflate(R.layout.fragment_chat, new FrameLayout(this), false);
        View notice = root.findViewById(R.id.keysetNotice);
        if (notice != null) {
            ((TextView) notice.findViewById(R.id.keysetNoticeText))
                    .setText(changed
                            ? R.string.e2ee_keyset_changed_notice
                            : R.string.e2ee_downgrade_notice);
            ((TextView) notice.findViewById(R.id.keysetNoticeAction))
                    .setText(changed
                            ? R.string.e2ee_keyset_notice_action
                            : R.string.e2ee_downgrade_notice_action);
            notice.setVisibility(View.VISIBLE);
        }
        return root;
    }

    /** The trust-row states the fragment can render on the verification card. */
    private enum TrustPreview { NOT_VERIFIED, VERIFIED, UNAVAILABLE }

    private View renderEncryption(TrustPreview trust) {
        View root = LayoutInflater.from(this)
                .inflate(R.layout.fragment_encryption, new FrameLayout(this), false);
        View card = root.findViewById(R.id.verificationCard);
        if (card != null) {
            ((TextView) card.findViewById(R.id.verificationCode))
                    .setText(SAMPLE_CODE);
            TextView hint = card.findViewById(R.id.verifyHint);
            if (hint != null) {
                hint.setText(getString(R.string.e2ee_safety_code_body, "peer"));
            }
            ImageView icon = card.findViewById(R.id.trustIcon);
            TextView state = card.findViewById(R.id.trustStateText);
            int label = switch (trust) {
                case VERIFIED -> R.string.e2ee_verify_state_verified;
                case UNAVAILABLE -> R.string.e2ee_verify_state_unavailable;
                default -> R.string.e2ee_verify_state_not_verified;
            };
            int iconRes = switch (trust) {
                case VERIFIED -> R.drawable.ic_check_circle;
                case UNAVAILABLE -> R.drawable.ic_error_outline;
                default -> R.drawable.ic_help_outline;
            };
            int colorAttr = trust == TrustPreview.VERIFIED
                    ? androidx.appcompat.R.attr.colorPrimary
                    : com.google.android.material.R.attr.colorOnSurfaceVariant;
            if (icon != null) {
                icon.setImageResource(iconRes);
                icon.setImageTintList(android.content.res.ColorStateList.valueOf(
                        com.google.android.material.color.MaterialColors.getColor(
                                icon, colorAttr)));
            }
            if (state != null) {
                state.setText(label);
            }
            View verifyButton = card.findViewById(R.id.verifyButton);
            if (verifyButton != null) {
                verifyButton.setVisibility(
                        trust == TrustPreview.VERIFIED ? View.GONE : View.VISIBLE);
                verifyButton.setEnabled(trust != TrustPreview.UNAVAILABLE);
            }
            card.setVisibility(View.VISIBLE);
        }
        return root;
    }
}
