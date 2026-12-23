package wasidremin.gmccpa

import android.content.pm.ApplicationInfo

/**
 * Pure: whether this build acts on the scripted `--es run` commands ([MainActivity] `handleRunExtra`).
 * MainActivity is the launcher, so any app on the head unit can start it with extras, and among the
 * commands are one that forgets the phone and ones that fake a route or a call. They exist for the
 * emulator, whose build is debuggable; the Play build is not, and has nobody to send them (the car
 * has no adb). Open to every app until 2026-12-23.
 */
internal fun takesBenchCommands(appFlags: Int): Boolean = appFlags and ApplicationInfo.FLAG_DEBUGGABLE != 0
