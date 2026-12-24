package com.nexachat.feature.bot.owner.adapter;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.FieldError;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Row;
import java.util.ArrayList;
import java.util.List;

/**
 * Native editable ordered command rows (name, description, optional usage
 * suffix). Rows are identified by position, errors are matched by the exact
 * indexed field path produced by {@link BotCommandsEditorRules}, and edits are
 * reported whole-row so the owning controller can keep the atomic draft in the
 * view model.
 */
public final class BotCommandEditorAdapter
        extends RecyclerView.Adapter<BotCommandEditorAdapter.RowHolder> {
    public interface Listener {
        void onRowEdited(int position, @NonNull Row row);
        void onRemoveRow(int position);
    }

    private final Listener listener;
    private final List<Row> rows = new ArrayList<>();
    private List<FieldError> errors = List.of();

    public BotCommandEditorAdapter(@NonNull Listener listener) {
        this.listener = listener;
    }

    public void submitRows(@Nullable List<Row> updated) {
        rows.clear();
        if (updated != null) rows.addAll(updated);
        notifyDataSetChanged();
    }

    public void submitErrors(@Nullable List<FieldError> updated) {
        errors = updated == null ? List.of() : List.copyOf(updated);
        notifyDataSetChanged();
    }

    public int rowCount() { return rows.size(); }

    @NonNull
    @Override public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_bot_command_editor, parent, false);
        return new RowHolder(view);
    }

    @Override public void onBindViewHolder(@NonNull RowHolder holder, int position) {
        holder.bind(position, rows.get(position), errors);
    }

    @Override public int getItemCount() {
        return rows.size();
    }

    @Override public long getItemId(int position) {
        return position;
    }

    private static String errorText(@NonNull Context context, @Nullable FieldError error) {
        if (error == null) return null;
        if ("duplicate".equals(error.code())) {
            return context.getString(R.string.bot_owner_command_duplicate);
        }
        return context.getString(R.string.bot_owner_validation_failed);
    }

    final class RowHolder extends RecyclerView.ViewHolder {
        private final TextInputLayout nameLayout;
        private final TextInputLayout descriptionLayout;
        private final TextInputLayout usageLayout;
        private final EditText nameInput;
        private final EditText descriptionInput;
        private final EditText usageInput;
        private final MaterialButton removeButton;
        private boolean binding;
        private int boundPosition = RecyclerView.NO_POSITION;

        RowHolder(@NonNull View itemView) {
            super(itemView);
            nameLayout = itemView.findViewById(R.id.botCommandNameLayout);
            descriptionLayout = itemView.findViewById(R.id.botCommandDescriptionLayout);
            usageLayout = itemView.findViewById(R.id.botCommandUsageLayout);
            nameInput = itemView.findViewById(R.id.botCommandNameInput);
            descriptionInput = itemView.findViewById(R.id.botCommandDescriptionInput);
            usageInput = itemView.findViewById(R.id.botCommandUsageInput);
            removeButton = itemView.findViewById(R.id.botCommandRemoveButton);

            TextWatcher watcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count,
                                                        int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before,
                                                    int count) { }
                @Override public void afterTextChanged(Editable s) {
                    if (binding) return;
                    int position = boundPosition;
                    if (position == RecyclerView.NO_POSITION || position >= rows.size()) return;
                    listener.onRowEdited(position, currentRow());
                }
            };
            nameInput.addTextChangedListener(watcher);
            descriptionInput.addTextChangedListener(watcher);
            usageInput.addTextChangedListener(watcher);
            removeButton.setOnClickListener(v -> {
                int position = boundPosition;
                if (position != RecyclerView.NO_POSITION && position < rows.size()) {
                    listener.onRemoveRow(position);
                }
            });
        }

        void bind(int position, @Nullable Row row, List<FieldError> fieldErrors) {
            binding = true;
            boundPosition = position;
            String command = row == null ? null : row.command();
            String description = row == null ? null : row.description();
            String suffix = row == null ? null : row.usageSuffix();
            setText(nameInput, command);
            setText(descriptionInput, description);
            setText(usageInput, suffix);
            nameLayout.setError(errorFor(fieldErrors, position, "command"));
            descriptionLayout.setError(errorFor(fieldErrors, position, "description"));
            usageLayout.setError(errorFor(fieldErrors, position, "usageSuffix"));
            binding = false;
        }

        private Row currentRow() {
            return new Row(text(nameInput), text(descriptionInput),
                    emptyToNull(text(usageInput)));
        }

        @Nullable
        private String errorFor(List<FieldError> fieldErrors, int position, String field) {
            String prefix = "commands[" + position + "]." + field;
            for (FieldError error : fieldErrors) {
                if (prefix.equals(error.field())) {
                    return errorText(itemView.getContext(), error);
                }
            }
            return null;
        }
    }

    private static void setText(EditText input, @Nullable String value) {
        String next = value == null ? "" : value;
        if (!next.contentEquals(input.getText())) {
            input.setText(next);
            input.setSelection(next.length());
        }
    }

    @Nullable
    private static String text(EditText input) {
        CharSequence value = input.getText();
        return value == null ? null : value.toString();
    }

    @Nullable
    private static String emptyToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
