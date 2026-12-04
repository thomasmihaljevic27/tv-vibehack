package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.AttributeSet;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The date line ("Friday, December 4th"). A TextClock can't write ordinals (4th, 22nd), so this formats the
 * date itself with @string/date_format and, where @bool/date_ordinal is set (English), adds the day's
 * suffix. With the suffix on, the pattern has to end on the day ("EEEE, MMMM d"), since that's where it goes.
 *
 * Refreshed on the minute tick and whenever the date, time, time zone or language changes, only while the
 * view is on screen, like TextClock.
 */
public class DateText extends TextView {

    private final BroadcastReceiver ticks = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            refresh();
        }
    };

    public DateText(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        refresh();   // a correct date in the layout preview and before the first tick
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);   // also catches midnight if DATE_CHANGED is late
        f.addAction(Intent.ACTION_DATE_CHANGED);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_LOCALE_CHANGED);
        getContext().registerReceiver(ticks, f);
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        getContext().unregisterReceiver(ticks);
        super.onDetachedFromWindow();
    }

    private void refresh() {
        Date now = new Date();
        // A new formatter each time: picks up a changed language or time zone, and runs once a minute at most.
        String text = new SimpleDateFormat(getResources().getString(R.string.date_format), Locale.getDefault())
                .format(now);
        if (getResources().getBoolean(R.bool.date_ordinal)) {
            int day = Integer.parseInt(new SimpleDateFormat("d", Locale.ROOT).format(now));
            text += ordinal(day);
        }
        // Only on a real change: setText() asks for a new layout, which would also move MainActivity's divider.
        if (!text.contentEquals(getText())) setText(text);
    }

    /** English ordinal suffix: 1st 2nd 3rd 4th ... 11th 12th 13th ... 21st 22nd 23rd ... 31st. */
    static String ordinal(int day) {
        if (day >= 11 && day <= 13) return "th";   // the teens are the exception to the last-digit rule
        switch (day % 10) {
            case 1: return "st";
            case 2: return "nd";
            case 3: return "rd";
            default: return "th";
        }
    }
}
