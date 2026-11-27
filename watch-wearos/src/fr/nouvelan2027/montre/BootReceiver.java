package fr.nouvelan2027.montre;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Redémarrage de la montre : le service repart tout seul et se reconnecte au Pi. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            MainActivity.relock(context); // au démarrage, toujours en kiosque
            context.startForegroundService(new Intent(context, WatchService.class));
        }
    }
}
