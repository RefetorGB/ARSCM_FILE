package com.arscm.explorer;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Универсальный список: иконка/миниатюра + заголовок + подпись. */
public class RowAdapter extends BaseAdapter {

    public static class Row {
        public final String title;
        public final String subtitle;
        public final int icon;
        public final Object tag;
        public String thumb; // ключ миниатюры (null — без миниатюры)
        public boolean checked; // выделен (режим множественного выбора)

        public Row(String title, String subtitle, int icon, Object tag) {
            this.title = title;
            this.subtitle = subtitle;
            this.icon = icon;
            this.tag = tag;
        }
    }

    private static class Holder {
        ImageView icon;
        TextView title, subtitle;
        android.graphics.drawable.Drawable bg;
    }

    private final LayoutInflater inf;
    private final List<Row> rows = new ArrayList<>();
    private Thumbs thumbs;
    private Thumbs.Source source;

    public RowAdapter(Context c) {
        inf = LayoutInflater.from(c);
    }

    public void setThumbs(Thumbs t, Thumbs.Source s) {
        thumbs = t;
        source = s;
    }

    public void set(List<Row> list) {
        rows.clear();
        rows.addAll(list);
        notifyDataSetChanged();
    }

    public List<Row> rows() {
        return rows;
    }

    @Override
    public int getCount() {
        return rows.size();
    }

    @Override
    public Row getItem(int position) {
        return rows.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View v, ViewGroup parent) {
        Holder h;
        if (v == null) {
            v = inf.inflate(R.layout.item_row, parent, false);
            h = new Holder();
            h.icon = v.findViewById(R.id.icon);
            h.title = v.findViewById(R.id.title);
            h.subtitle = v.findViewById(R.id.subtitle);
            h.bg = v.getBackground();
            v.setTag(h);
        } else {
            h = (Holder) v.getTag();
        }
        Row r = rows.get(position);
        if (r.checked) {
            android.util.TypedValue tv = new android.util.TypedValue();
            v.getContext().getTheme().resolveAttribute(com.google.android.material.R.attr.colorSecondaryContainer, tv, true);
            v.setBackgroundColor(tv.data);
        } else {
            v.setBackground(h.bg);
        }
        h.title.setText(r.title);
        h.subtitle.setText(r.subtitle);
        h.subtitle.setVisibility(r.subtitle == null || r.subtitle.isEmpty() ? View.GONE : View.VISIBLE);
        if (r.thumb != null && thumbs != null && source != null) {
            thumbs.bind(h.icon, r.thumb, source, r.icon);
        } else {
            h.icon.setTag(null);
            h.icon.setImageResource(r.icon);
        }
        return v;
    }
}
