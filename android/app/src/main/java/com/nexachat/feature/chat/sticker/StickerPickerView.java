package com.nexachat.feature.chat.sticker;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.feature.chat.SharedContent;
import java.util.ArrayList;
import java.util.List;

/**
 * In-chat sticker panel shown above the composer: a horizontal strip of pack
 * covers on top and a 4-column sticker grid below. Tapping a sticker reports
 * it through {@link OnStickerSelectedListener}; the panel stays open so
 * stickers can be chained.
 */
public final class StickerPickerView extends LinearLayout {

    public interface OnStickerSelectedListener {
        void onStickerSelected(@NonNull SharedContent.Sticker sticker);
    }

    private static final int GRID_SPAN_COUNT = 4;

    private RecyclerView packStrip;
    private RecyclerView stickerGrid;
    private StickerAdapter stickerAdapter;
    private PackStripAdapter packAdapter;
    @Nullable private OnStickerSelectedListener listener;
    private List<StickerPack> packs = List.of();
    private int selectedPack = -1;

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
        packStrip.setLayoutManager(
                new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
        stickerGrid.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(
                context, GRID_SPAN_COUNT));
        packAdapter = new PackStripAdapter();
        packStrip.setAdapter(packAdapter);
        stickerAdapter = new StickerAdapter(sticker -> {
            if (listener != null) {
                listener.onStickerSelected(sticker);
            }
        });
        stickerGrid.setAdapter(stickerAdapter);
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

    public void setPacks(@NonNull List<StickerPack> next) {
        packs = List.copyOf(next);
        packAdapter.submit(packs);
        showPack(packs.isEmpty() ? -1 : 0);
    }

    public void setOnStickerSelectedListener(@Nullable OnStickerSelectedListener listener) {
        this.listener = listener;
    }

    /** Swaps the grid to the pack at {@code index}, or clears it for -1. */
    public void showPack(int index) {
        if (index < 0 || index >= packs.size()) {
            selectedPack = -1;
            packAdapter.select(-1);
            stickerAdapter.submitList(List.of());
            return;
        }
        selectedPack = index;
        packAdapter.select(index);
        StickerPack pack = packs.get(index);
        List<SharedContent.Sticker> stickers = new ArrayList<>(pack.getStickerIds().size());
        for (String stickerId : pack.getStickerIds()) {
            stickers.add(new SharedContent.Sticker(pack.getId(), stickerId));
        }
        stickerAdapter.submitList(stickers);
        stickerGrid.scrollToPosition(0);
    }

    public int getSelectedPackIndex() {
        return selectedPack;
    }

    /** Horizontal strip of pack covers; tapping a cover swaps the grid below. */
    private final class PackStripAdapter extends RecyclerView.Adapter<PackStripAdapter.Holder> {

        private List<StickerPack> items = List.of();
        private int selected = -1;

        void submit(@NonNull List<StickerPack> next) {
            List<StickerPack> previous = items;
            items = List.copyOf(next);
            int common = Math.min(previous.size(), items.size());
            for (int i = 0; i < common; i++) {
                if (previous.get(i) != items.get(i)) notifyItemChanged(i);
            }
            if (previous.size() > common) notifyItemRangeRemoved(common, previous.size() - common);
            if (items.size() > common) notifyItemRangeInserted(common, items.size() - common);
        }

        void select(int index) {
            if (selected == index) return;
            int previous = selected;
            selected = index;
            if (previous >= 0 && previous < items.size()) {
                notifyItemChanged(previous);
            }
            if (index >= 0 && index < items.size()) {
                notifyItemChanged(index);
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull android.view.ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_sticker_pack, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            StickerPack pack = items.get(position);
            Context context = holder.itemView.getContext();
            String packName = context.getString(pack.getNameRes());
            holder.cover.setContentDescription(
                    context.getString(R.string.sticker_pack_tab_cd, packName));
            holder.cover.setAlpha(position == selected ? 1f : 0.55f);
            holder.indicator.setVisibility(position == selected ? View.VISIBLE : View.GONE);
            holder.cover.setImageDrawable(null);
            Glide.with(holder.cover)
                    .load(pack.coverAssetPath())
                    .error(R.drawable.ic_sticker_24)
                    .into(holder.cover);
            holder.itemView.setOnClickListener(v -> {
                int adapterPosition = holder.getBindingAdapterPosition();
                if (adapterPosition != RecyclerView.NO_POSITION) {
                    showPack(adapterPosition);
                }
            });
        }

        @Override
        public void onViewRecycled(@NonNull Holder holder) {
            super.onViewRecycled(holder);
            Glide.with(holder.cover).clear(holder.cover);
            holder.cover.setImageDrawable(null);
            holder.itemView.setOnClickListener(null);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final ImageView cover;
            final View indicator;

            Holder(@NonNull View itemView) {
                super(itemView);
                cover = itemView.findViewById(R.id.packCover);
                indicator = itemView.findViewById(R.id.packIndicator);
            }
        }
    }
}
