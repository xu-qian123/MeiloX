# Lyric highlight timing

The full pre-conversation source build still stuttered on the user's device. This
does not establish a regression in the glass-outline change; the formerly smooth
APK is unavailable. Device rendering statistics alone did not explain the symptom.

Device diagnostics subsequently captured approximately 8 ms display frames while
the forwarding player's position stayed at 275223 ms for almost a second. A
trial interpolator then repeatedly advanced and snapped back to this stale value;
the user reported twitching. That trial was withdrawn and its interpolator removed.

The follow-up sample showed that forwarding and active-deck positions were identical:
both stayed unchanged for about one second. Direct deck sampling was therefore
removed; it did not fix the stall.

Media3 issue https://github.com/androidx/media/issues/3286 documents stale playback
positions with dynamic scheduling, enabled by default in the installed 1.11.1
library (also verified in its local bytecode). The upstream correction appears in
1.12.0-alpha01 release notes. Both ExoPlayer builders now explicitly disable dynamic
scheduling, retaining the stable dependency version and the same behavior after
AutoMix deck promotion. This uses more frequent playback-loop wakeups; power impact
has not been measured.

The lyric position previously updated in the same 50 ms loop that awaits scroll
and fade operations. The new display loop uses Compose frames independently. No
synthetic time advancement or drift correction remains. Seek previews still take
precedence. Device validation confirmed the workaround: the longest unchanged
position interval fell from 996 ms to 9 ms, typical position increments were 10 ms,
and there were no backward increments in the captured adjacent frames. The user
confirmed the same lyrics were now smooth.

Each karaoke row observes a derived clock limited to its active time range plus
the renderer's 700 ms animation tail. Main rows include their accompaniment's
earliest start and latest end. This avoids invalidating every retained row on
every display frame, while still restoring rows correctly after seeks.

Tests cover animation boundaries and snapshot invalidation of inactive rows.
Unit tests do not establish visual smoothness on the phone.

For device diagnosis, enable the Android log tag `MeiloXLyricClock` at DEBUG before
entering the lyric page. The first 240 display frames are logged in batches of 60
as `frameTimeMs,forwardingPositionMs,activeDeckPositionMs;`. No lyrics or track metadata
are logged. Disable the tag after collecting; normal use does not allocate these
buffers. Logs use INFO because this project's release rules remove Log.d calls.

After the successful isolated device check, the earlier glass-outline and manual
lyric-search improvements were restored from `temp/lyric-render-experiment/today-candidate`.
