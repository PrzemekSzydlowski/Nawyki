package pl.nawyki.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Budzik przypomnienia albo restart telefonu / zmiana czasu. */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (a != null && (a.equals(Intent.ACTION_BOOT_COMPLETED)
                || a.equals(Intent.ACTION_TIME_CHANGED)
                || a.equals(Intent.ACTION_TIMEZONE_CHANGED)
                || a.equals(Intent.ACTION_MY_PACKAGE_REPLACED)
                || a.equals("android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"))) {
            Reminders.schedule(ctx, System.currentTimeMillis());
        } else {
            Reminders.fire(ctx, intent.getLongExtra("at", 0));
        }
    }
}
