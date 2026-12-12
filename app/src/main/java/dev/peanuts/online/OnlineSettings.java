package dev.peanuts.online;

import android.app.Activity;
import android.widget.LinearLayout;

import dev.peanuts.ui.Feel;
import dev.peanuts.ui.PUi;

/**
 * Settings › Console › Online (SPEC 3.5): Online rooms for every game and Hide my internet address, built with Settings' own rows (LibrarySettings.add calls
 * {@link #rows}; SettingsSections puts them in their group, SettingsHelp explains them). Before consent Online rooms is off and turning it on opens the
 * consent page; it is on only after Turn on. Turning it on or off sets every game (OnlinePrefs.setAll).
 */
public final class OnlineSettings {
    private OnlineSettings() {}

    public static void rows(Activity a, LinearLayout card) {
        if (!RoomsArea.PROVIDER.available()) return;   // a release before the room server has a name: no rows, as the game page shows none
        PUi.Setting rooms = new PUi.Setting(a, "", "Online rooms", null);
        rooms.value(line(a)).toggle(a, OnlinePrefs.consent(a) && OnlinePrefs.all(a), (b, on) -> {
            if (!OnlinePrefs.consent(a)) {   // asked once, only through Turn on: the switch stays off until then
                if (on) {
                    b.setChecked(false);
                    ConsentPage.open(a, () -> { rooms.value(line(a)); b.setChecked(true); });   // with consent now: the switch sets every game
                }
                return;
            }
            Feel.toggled(b, on);
            OnlinePrefs.setAll(a, on);
        });
        rooms.view.setOnClickListener(v -> rooms.toggle.toggle());
        card.addView(rooms.view);
        PUi.Setting hide = new PUi.Setting(a, "", "Hide my internet address", null).value(OnlineText.HIDE_LINE)
                .toggle(a, OnlinePrefs.hide(a), (b, on) -> { Feel.toggled(b, on); OnlinePrefs.setHide(a, on); });
        hide.view.setOnClickListener(v -> hide.toggle.toggle());
        card.addView(hide.view);
    }

    private static String line(Activity a) { return OnlinePrefs.consent(a) ? OnlineText.SETTINGS_ROOMS_LINE : OnlineText.TILE_NO_CONSENT; }
}
