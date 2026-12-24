package com.nexachat.feature.chat.sticker.adapter;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.feature.chat.model.SharedContent;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.chat.sticker.model.EmojiCatalog;
import com.nexachat.feature.chat.sticker.model.StickerPack;
/**
 * In-chat emoji and sticker panel shown above the composer: a horizontal strip
 * on top with an emoji tab first followed by the sticker pack covers, and a
 * grid below that shows either the emoji catalog or the selected pack's
 * stickers. Tapping an emoji or a sticker reports it through the matching
 * listener; the panel stays open so picks can be chained.
 */
public final class StickerPickerView extends LinearLayout {

    public interface OnStickerSelectedListener {
        void onStickerSelected(@NonNull SharedContent.Sticker sticker);
    }

    public interface OnEmojiSelectedListener {
        void onEmojiSelected(@NonNull String emoji);
    }

    private static final int GRID_SPAN_COUNT = 4;
    private static final int TAB_EMOJI = 0;
    private static final int TAB_PACK = 1;

    private RecyclerView packStrip;
    private RecyclerView stickerGrid;
    private RecyclerView emojiGrid;
    private StickerAdapter stickerAdapter;
    private EmojiAdapter emojiAdapter;
    private PackStripAdapter packAdapter;
    @Nullable private OnStickerSelectedListener listener;
    @Nullable private OnEmojiSelectedListener emojiListener;
    private List<StickerPack> packs = List.of();
    private int selectedPack = -1;
    private boolean emojiTabSelected;

    public StickerPickerView(Context context) {
        super(context);
        init(context);
    }

    public StickerPickerView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public StickerPickerView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(@NonNull Context context) {
        setOrientation(VERTICAL);
        setContentDescription(context.getString(R.string.sticker_panel_cd));
        LayoutInflater.from(context).inflate(R.layout.view_sticker_picker, this, true);
        packStrip = findViewById(R.id.packStrip);
        stickerGrid = findViewById(R.id.stickerGrid);
        emojiGrid = findViewById(R.id.emojiGrid);
        packStrip.setLayoutManager(
                new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
        stickerGrid.setLayoutManager(new GridLayoutManager(context, GRID_SPAN_COUNT));
        GridLayoutManager emojiLayout = new GridLayoutManager(context,
                EmojiCatalog.spanCountForWidthDp(panelWidthDp(context)));
        emojiGrid.setLayoutManager(emojiLayout);
        emojiGrid.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    int widthDp = Math.round((right - left)
                            / context.getResources().getDisplayMetrics().density);
                    int spans = EmojiCatalog.spanCountForWidthDp(widthDp);
                    if (emojiLayout.getSpanCount() != spans) {
                        emojiLayout.setSpanCount(spans);
                    }
                });
        packAdapter = new PackStripAdapter();
        packStrip.setAdapter(packAdapter);
        stickerAdapter = new StickerAdapter(sticker -> {
            if (listener != null) {
                listener.onStickerSelected(sticker);
            }
        });
        stickerGrid.setAdapter(stickerAdapter);
        emojiAdapter = new EmojiAdapter(emoji -> {
            if (emojiListener != null) {
                emojiListener.onEmojiSelected(emoji);
            }
        });
        emojiGrid.setAdapter(emojiAdapter);
        emojiAdapter.submitList(EmojiCatalog.all());
        stickerGrid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                com.bumptech.glide.RequestManager requests = Glide.with(recyclerView);
                if (newState == RecyclerView.SCROLL_STATE_SETTLING) {
                    requests.pauseRequests();
                } else {
                    requests.resumeRequests();
                }
            }
        });
    }

    private static int panelWidthDp(@NonNull Context context) {
        return context.getResources().getConfiguration().screenWidthDp;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int effectiveHeightSpec = heightMeasureSpec;
        if (getParent() instanceof View parent && parent.getHeight() > 0) {
            int maxHeight = Math.round(parent.getHeight() * 0.42f);
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            if (mode == MeasureSpec.UNSPECIFIED || size > maxHeight) {
                effectiveHeightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            }
        }
        super.onMeasure(widthMeasureSpec, effectiveHeightSpec);
    }

    /** Submits the sticker packs and opens on the emoji tab by default. */
    public void setPacks(@NonNull List<StickerPack> next) {
        packs = List.copyOf(next);
        packAdapter.submit(packs);
        showEmojis();
    }

    public void setOnStickerSelectedListener(@Nullable OnStickerSelectedListener listener) {
        this.listener = listener;
    }

    public void setOnEmojiSelectedListener(@Nullable OnEmojiSelectedListener listener) {
        this.emojiListener = listener;
    }

    /** Selects the leading emoji tab and swaps the grid to the emoji catalog. */
    public void showEmojis() {
        selectedPack = -1;
        emojiTabSelected = true;
        packAdapter.selectEmoji();
        stickerAdapter.submitList(List.of());
        stickerGrid.setVisibility(View.GONE);
        emojiGrid.setVisibility(View.VISIBLE);
        emojiGrid.scrollToPosition(0);
    }

    /** Swaps the grid to the pack at {@code index}, or clears it for -1. */
    public void showPack(int index) {
        if (index < 0 || index >= packs.size()) {
            selectedPack = -1;
            emojiTabSelected = false;
            packAdapter.clearSelection();
            stickerAdapter.submitList(List.of());
            stickerGrid.setVisibility(View.GONE);
            emojiGrid.setVisibility(View.GONE);
            return;
        }
        selectedPack = index;
        emojiTabSelected = false;
        packAdapter.selectPack(index);
        StickerPack pack = packs.get(index);
        List<SharedContent.Sticker> stickers = new ArrayList<>(pack.getStickerIds().size());
        for (String stickerId : pack.getStickerIds()) {
            stickers.add(new SharedContent.Sticker(pack.getId(), stickerId));
        }
        emojiGrid.setVisibility(View.GONE);
        stickerGrid.setVisibility(View.VISIBLE);
        stickerAdapter.submitList(stickers);
        stickerGrid.scrollToPosition(0);
    }

    /** Selected pack index, or -1 when the emoji tab (or nothing) is selected. */
    public int getSelectedPackIndex() {
        return selectedPack;
    }

    /** True while the leading emoji tab owns the grid. */
    public boolean isEmojiTabSelected() {
        return emojiTabSelected;
    }

    /**
     * Horizontal tab strip: the emoji tab sits at position 0 and the pack
     * covers follow at positions 1..n. Tapping a tab swaps the grid below.
     */
    private final class PackStripAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private List<StickerPack> items = List.of();
        private int selected = -1;
        private boolean emojiSelected = false;

        public void submit(@NonNull List<StickerPack> next) {
            List<StickerPack> previous = items;
            items = List.copyOf(next);
            int common = Math.min(previous.size(), items.size());
            for (int i = 0; i < common; i++) {
                if (previous.get(i) != items.get(i)) notifyItemChanged(i + 1);
            }
            if (previous.size() > common) {
                notifyItemRangeRemoved(common + 1, previous.size() - common);
            }
            if (items.size() > common) {
                notifyItemRangeInserted(common + 1, items.size() - common);
            }
        }

        public void selectEmoji() {
            if (emojiSelected && selected == -1) return;
            boolean wasEmoji = emojiSelected;
            int previous = selected;
            emojiSelected = true;
            selected = -1;
            if (!wasEmoji) notifyItemChanged(0);
            if (previous >= 0 && previous < items.size()) notifyItemChanged(previous + 1);
        }

        public void selectPack(int index) {
            if (!emojiSelected && selected == index) return;
            boolean wasEmoji = emojiSelected;
            int previous = selected;
            emojiSelected = false;
            selected = index;
            if (wasEmoji) notifyItemChanged(0);
            if (previous >= 0 && previous < items.size() && previous != index) {
                notifyItemChanged(previous + 1);
            }
            if (index >= 0 && index < items.size()) notifyItemChanged(index + 1);
        }

        public void clearSelection() {
            boolean wasEmoji = emojiSelected;
            int previous = selected;
            emojiSelected = false;
            selected = -1;
            if (wasEmoji) notifyItemChanged(0);
            if (previous >= 0 && previous < items.size()) notifyItemChanged(previous + 1);
        }

        @Override
        public int getItemViewType(int position) {
            return position == 0 ? TAB_EMOJI : TAB_PACK;
        }

        @Override
        public int getItemCount() {
            return items.size() + 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(
                @NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == TAB_EMOJI) {
                return new EmojiTabHolder(inflater.inflate(R.layout.item_emoji_tab, parent, false));
            }
            return new PackHolder(inflater.inflate(R.layout.item_sticker_pack, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof EmojiTabHolder emojiHolder) {
                Context context = emojiHolder.itemView.getContext();
                emojiHolder.glyph.setText(EmojiCatalog.tabGlyph());
                emojiHolder.itemView.setContentDescription(context.getString(R.string.emoji_tab_cd));
                emojiHolder.itemView.setSelected(emojiSelected);
                emojiHolder.glyph.setAlpha(emojiSelected ? 1f : 0.55f);
                emojiHolder.indicator.setVisibility(emojiSelected ? View.VISIBLE : View.GONE);
                emojiHolder.itemView.setOnClickListener(v -> showEmojis());
                return;
            }
            PackHolder packHolder = (PackHolder) holder;
            int packIndex = position - 1;
            if (packIndex < 0 || packIndex >= items.size()) return;
            StickerPack pack = items.get(packIndex);
            Context context = packHolder.itemView.getContext();
            String packName = context.getString(pack.getNameRes());
            boolean isSelected = !emojiSelected && packIndex == selected;
            packHolder.itemView.setContentDescription(
                    context.getString(R.string.sticker_pack_tab_cd, packName));
            packHolder.itemView.setSelected(isSelected);
            packHolder.cover.setAlpha(isSelected ? 1f : 0.55f);
            packHolder.indicator.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            packHolder.cover.setImageDrawable(null);
            Glide.with(packHolder.cover)
                    .load(pack.coverAssetPath())
                    .error(R.drawable.ic_sticker_24)
                    .into(packHolder.cover);
            packHolder.itemView.setOnClickListener(v -> {
                int adapterPosition = packHolder.getBindingAdapterPosition();
                if (adapterPosition > 0) {
                    showPack(adapterPosition - 1);
                }
            });
        }

        @Override
        public void onViewRecycled(@NonNull RecyclerView.ViewHolder holder) {
            super.onViewRecycled(holder);
            holder.itemView.setOnClickListener(null);
            if (holder instanceof PackHolder packHolder) {
                Glide.with(packHolder.cover).clear(packHolder.cover);
                packHolder.cover.setImageDrawable(null);
            }
        }
    }

    private static final class EmojiTabHolder extends RecyclerView.ViewHolder {
        public final TextView glyph;
        public final View indicator;

        public EmojiTabHolder(@NonNull View itemView) {
            super(itemView);
            glyph = itemView.findViewById(R.id.emojiTabGlyph);
            indicator = itemView.findViewById(R.id.emojiTabIndicator);
        }
    }

    private static final class PackHolder extends RecyclerView.ViewHolder {
        public final ImageView cover;
        public final View indicator;

        public PackHolder(@NonNull View itemView) {
            super(itemView);
            cover = itemView.findViewById(R.id.packCover);
            indicator = itemView.findViewById(R.id.packIndicator);
        }
    }
}
