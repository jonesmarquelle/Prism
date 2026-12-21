# Prism guide

How to set Prism up the way you like it: signing in, bringing your music over from Spotify and other apps, moving to a new phone, and what's on each settings page.

New to Prism? Install it first ([how to install](../README.md#install)), then come back here. Prism also has a Guide of its own: **Settings → Guide**, with every tip by topic and a one-minute **First steps** tour.

**Contents**

1. [Getting started](#1-getting-started)
2. [Spotify](#2-spotify)
3. [Bring your music over](#3-bring-your-music-over)
4. [A new phone, and backups](#4-a-new-phone-and-backups)
5. [How Settings works](#5-how-settings-works)
6. [What's on each settings page](#6-whats-on-each-settings-page)
7. [Looks](#7-looks)
8. [Lyrics and Sing](#8-lyrics-and-sing)
9. [Downloads and mobile data](#9-downloads-and-mobile-data)
10. [TV, car, speakers and computer](#10-tv-car-speakers-and-computer)
11. [Replay, Rewind and finding new music](#11-replay-rewind-and-finding-new-music)
12. [Getting help](#12-getting-help)

---

## 1. Getting started

### The first screen

The first time you open Prism, you can pick one of these:

| Choice | What it does |
|---|---|
| **Sign in with Google** | Uses your YouTube Music account: your library, history and recommendations. |
| **Make a Prism account** | A name and a picture, kept on this phone. No email, no password, no server. |
| **Skip for now** | Start listening straight away. You can sign in any time later. |
| **Restore from a backup** | Bring everything over from a Prism backup file (see [section 4](#4-a-new-phone-and-backups)). |

Signing in is optional. Without it, Prism still plays, searches, makes mixes and keeps your likes and playlists on the phone.

### Signing in to YouTube Music later

- On the Settings front page, tap the account card at the top (**Sign in to YouTube Music**).
- Google's own sign-in page opens inside Prism. Your password goes to Google, not to Prism.
- **Sign out**, **Switch account** and **Add a Google account** are on that same card.
- If you have a Prism account too, signing out offers **Keep a copy** of your YouTube playlists, saved albums and artists in it. Liked songs, downloads and Replay stay either way.

<details>
<summary><b>Google won't let me sign in inside the app</b></summary>
<br>

Sometimes Google blocks sign-ins inside apps. On the sign-in screen, tap **Use cookie** at the top. Sign in to music.youtube.com in a browser on a computer, copy the request's `Cookie` header from the browser's developer tools, and paste it in. It's stored only on your phone. Treat it like a password: anyone who has it can use your account.
</details>

---

## 2. Spotify

Prism plays music from YouTube Music, but it can read your Spotify library and keep your playlists and likes in step. Go to **Settings → Accounts & sharing → Spotify**. **Connect Spotify** offers two ways:

| | Sign in to Spotify | Use your own developer app |
|---|---|---|
| Setup | One sign-in, nothing else | About three minutes, once |
| Spotify account | Free or Premium | Needs Premium (Spotify's rule) |
| Liked songs and your playlists | Yes | Yes |
| Playlists you follow | Yes, the first 50 | No |
| Likes both ways (like in Prism, liked on Spotify) | No, read only | Yes |
| Recent plays, top songs and artists | No | Yes |
| Spotify's canvas (the looping videos) | Yes | No |
| Official | No | Yes, Spotify's own API |

### Way 1: Sign in to Spotify

1. **Settings → Accounts & sharing → Spotify → Sign in to Spotify.**
2. Read the **Before you sign in** screen, then tap **Sign in**. Spotify's own login page opens inside Prism.
3. Sign in with the code Spotify emails you, or with a password. The Google, Facebook and Apple buttons don't work inside apps.

**Before you choose it:** this way isn't offered by Spotify and is against Spotify's terms. Spotify could stop it working at any time, or act on your account. Prism only *reads* your liked songs and playlists and never changes anything on Spotify. The sign-in stays on your phone and is never put in a backup.

Once you're signed in, the Spotify card has switches for **Your playlists** (with **Keep in step**), **Followed playlists too**, **Liked Songs**, and **Also on mobile data**. Prism reads your playlists and likes once a day on Wi-Fi, and again when you open a playlist that changed. If Spotify ends the sign-in, the card says so with **Sign in again**.

### Way 2: Use your own developer app

This is Spotify's official way, but you need Spotify Premium to make the app. Prism walks you through it in **Settings → Accounts & sharing → Spotify → Use your own developer app**:

1. Tap **Open the dashboard** and log in to [Spotify's developer dashboard](https://developer.spotify.com/dashboard). Accept the developer terms if it asks.
2. Tap **Create app**. Any name and description will do (for example "My Prism"). The website can stay empty.
3. Under **Redirect URIs**, add exactly `http://127.0.0.1:43827/callback` (in Prism, tap the **Redirect URI** row to copy it), then tap **Add**.
4. Under "Which API/SDKs are you planning to use?", tick **Web API**. Agree to the terms and tap **Save**.
5. In your new app's settings, copy the **Client ID**. Prism doesn't need the Client secret.
6. Paste the Client ID into Prism and tap **Connect**. Spotify asks you to agree, then sends you back to Prism.

If Spotify later says your account isn't allowed, open your app's **User Management** in the dashboard and add your own Spotify name and email.

### Spotify's canvas

The short looping videos Spotify shows behind some songs. This needs **Sign in to Spotify** (way 1).

- Right after you sign in, Prism asks **Show Spotify's canvas?** Tap **Turn on**, or **Not now**.
- Later: **Settings → Player → Cover → Canvas → Spotify's canvas first**.
- Where Spotify has no canvas for a song, Prism Canvas shows instead (an animated cover or a loop from the music video).
- To turn the canvas off for one song, use the switches in the player's **⋯** menu.

### Disconnecting

**Disconnect Spotify** on the Spotify card. Tick **Keep the playlists as Prism playlists** if you want to keep them in Prism.

---

## 3. Bring your music over

### A Spotify playlist, from its link

1. On Spotify, copy the link of any **public** playlist (Share → Copy link).
2. In Prism: **Library → Import playlists → From a Spotify link**. Tap **Paste**, then **Load playlist**.
3. Check the preview and tap **Bring it in**.

Without a Spotify sign-in, Prism reads the first 100 songs from the link's public page. Signed in to Spotify in Prism, it reads the whole playlist. You can also open or share a Spotify playlist link with Prism and it goes straight to this screen.

### Playlists from Spotify, Apple Music and other apps (TuneMyMusic)

For moving many playlists at once into your YouTube Music account:

1. Sign in to YouTube Music in Prism first.
2. **Library → Import playlists → From another service**. Pick **From Spotify**, **From Apple Music** or **From another service or a file**. TuneMyMusic opens in your browser.
3. On TuneMyMusic, sign in to the app you're leaving and pick the playlists.
4. Choose **YouTube Music** as the destination and sign in with the same Google account you use in Prism.
5. When the transfer finishes, come back to Prism and tap **Sync library now**. The playlists show up in **Library → Playlists**.

TuneMyMusic is a separate service, and its free plan has limits. Prism never shares its own sign-in with it.

### Your listening history (for Replay, Rewind and your mixes)

**Settings → Accounts & sharing → Bring your history.** Prism shows a preview first, and you tick what to bring before tapping **Bring them**.

| From | What to get | What Prism brings in |
|---|---|---|
| **Spotify** | On spotify.com: Account → Privacy → **Download your data**. "Account data" arrives in a few days (your last year of plays). "Extended streaming history" can take up to 30 days but has every play since you joined. Pick the zip as it came, or the JSON files in it. | Listening history, Liked Songs (and, if you choose, also like them on YouTube Music), playlists, saved albums, followed artists |
| **YouTube Music** | On [takeout.google.com](https://takeout.google.com): pick YouTube and YouTube Music, history only, as JSON. Pick the zip or `watch-history.json`. | Your listening history |
| **Last.fm** | Connect Last.fm first (see below). | Your scrobbles. Last.fm now asks for a paid Last.fm Pro subscription for this, so the Spotify or Google download is the free way. |

Imported plays count in Replay and Rewind. Whether they also shape your mixes is your choice: **Settings → Recommendations → History → Imported plays shape your mixes**.

To keep your YouTube Music history in step from now on, turn on **Keep your YouTube Music history in step** on the same screen (signed in only).

### Music files on your phone

- **Library → Local files**, then **Allow access to music files**. MP3, M4A, FLAC, OGG, WAV and more. Prism only reads them; they stay where they are.
- **Choose folders** leaves folders out.
- **Settings → Downloads & data → Use your own song files** (off by default): when you have a song as a file, Prism plays your file instead of streaming it. It's only used when the title, artist and length match.

### Last.fm scrobbling

**Settings → Accounts & sharing → Other services → Last.fm.** You connect on Last.fm's own page, so Prism never sees your password. A song counts after half of it, or four minutes.

---

## 4. A new phone, and backups

### Making a backup

**Settings → Backup & about → Back up.** Tick what goes in, tap **Choose where**, and save the `.zip` (to your Drive, a computer, anywhere).

| Part | What's in it |
|---|---|
| **Settings & Looks** | Everything you've set, your Looks, fonts and backgrounds |
| **Library** | Prism playlists, folders and pins, starred artists, your covers, Blends, which songs are downloaded |
| **Listening history & Replay** | What you've played, likes, Replay and Rewind, saved lyrics, recent searches |
| **Accounts** | Your YouTube Music sign-in, your Prism account and your Last.fm connection. Keep this file private: it can sign in as you. |
| **Downloaded songs** | The audio itself (off by default; otherwise songs are downloaded again after a restore) |

### Restoring on the new phone

Install Prism, then tap **Restore from a backup** on the first screen (or **Settings → Backup & about → Restore from a backup**). The parts in the file replace the ones on the phone, and Prism restarts.

**Not in any backup, on purpose:** your Spotify sign-in, your Discord sign-in, and devices paired with Prism Connect. Sign in to those again on the new phone.

### Your phone and your computer, in sync at home (new in 1.9.0)

Once Prism for Windows is paired with your phone, the two keep each other up to date whenever they're on the same Wi-Fi: Prism playlists and folders, saved albums and playlists, tags, your own covers, lyric timing and your own synced lyrics, hidden songs and dislikes, Replay plays, and your Looks and settings. It goes straight between your devices: no server and no new sign-in.

1. On the computer, open **Settings → Speakers & TVs → Sync**. It shows a QR code. (Signing the computer in from your phone the first time does this for you.)
2. On your phone, open **Settings → Speakers & TVs → Sync → Pair a device** and scan it, or type the code the computer shows.
3. That's it. Syncing happens by itself while Prism is open or playing. **Sync now** syncs at once.

- Nothing runs until you pair a device.
- Don't want the same Look and settings on both? Turn off **Keep look and settings the same**.
- Never synced: your sign-in, downloaded songs (only which playlists are kept downloaded), and settings that belong to one device, like its sound output or window size.
- On Windows, choose **Allow** when Windows asks whether Prism can use your network, and set your home Wi-Fi to **Private network** in Windows settings.
- **Likes:** signed in to YouTube Music, they travel through your account, on any network, like your YouTube playlists. Between two devices that are both signed out, home sync carries them. A like that came from another device is never sent to a YouTube account.

### Keeping playlists on every device

**Settings → Accounts & sharing → Keep Prism's playlists in your YouTube account** (new in 1.9.0, off by default). Each playlist you make in Prism gets a private copy in your YouTube Music account, so it's there on any phone, TV or computer signed in to it. Changes on either side follow. Playlists you made on YouTube are never changed.

---

## 5. How Settings works

- **Search** is at the top of Settings, and behind the 🔍 on every settings page. Old names still work: if a setting moved, searching for what it used to be called finds it.
- **ⓘ** next to a setting explains what it does. Tap it again to hide it.
- A **dot** marks a setting you've changed from the default.
- **⋯ → Reset this page** puts one page back to its defaults, after showing what will change.
- New options are always **off** until you turn them on.
- **Performance mode** (on the Settings front page) is for slower phones. It pauses blur and frosted glass, moving backgrounds, animated covers, the visualizer and animations. Every feature still works, and your own choices come back when you turn it off. You can pick which parts it pauses.

---

## 6. What's on each settings page

Settings has 17 pages in five groups.

### Make it yours

| Page | What you'll find there |
|---|---|
| **Looks** | Whole looks in one tap, your saved Looks, Community Looks, **Get a Look**, and **Day and night** (one Look by day, another by night). See [section 7](#7-looks). |
| **Theme & colors** | Light or dark theme, **Reduce motion**, your accent color (fixed, from the cover, or from the system), page backgrounds, glass and blur, widget colors |
| **Text & icons** | Font (also your own font file) and text size, **Likes as stars**, corner roundness, buttons |
| **Player** | The player's layout and background, the progress bar, cover size and shape, **Animated covers** and **Canvas**, what shows on the player, **Immersive mode**, the lock screen player, **Desk mode** |
| **Lyrics & Sing** | Lyric styles and animation, text size and font, colors and effects, translations and romanizing, lyric sources and timing, Sing. See [section 8](#8-lyrics-and-sing). |
| **Home & Library** | **Customize Home**, how Search opens, the Replay card, Library's tiles, tabs and buttons, how lists look, artist pages |
| **Tabs & mini player** | The tab bar's style and color, which tabs show and which one Prism opens on, the mini player's style and buttons |

### Listening

| Page | What you'll find there |
|---|---|
| **Playback** | What plays when your queue ends, music videos and explicit songs, queue and shuffle, **Transitions** (crossfade, **Blend when I skip**, DJ-style beat matching), start-up speed and pitch, the sleep timer fade, **Stop when swiped away**, **Phone face down** |
| **Sound & quality** | **Lossless playback**, quality on mobile data, Premium quality, video quality, **Same loudness for every song**, **Prism Spatial**, the **Equalizer**, **Skip silence** |
| **Gestures & buttons** | What taps and swipes do on the cover and the mini player, holding next or previous to seek, haptics, **Swipe up for the queue**, notification and car buttons, **Lock to portrait**, picture-in-picture |

### Your music

| Page | What you'll find there |
|---|---|
| **Downloads & data** | **Manage downloads**, **Download on Wi-Fi only**, **Download liked songs automatically**, your own song files, **Smart Downloads**, **Data saver** and what mobile data is used for |
| **Recommendations** | **Your artists**, new release notifications, **Exclusions**, **Skip AI-made songs**, **Swipe feed (preview)**, tuning your radios (familiar or new, hits or deep cuts, calm or energetic), **Pause history**, Replay's options and notifications |

### Connections

| Page | What you'll find there |
|---|---|
| **Car** | Android Auto: **Lyrics in the car** and their style, **Folders in the car**, **Buttons in the car**. Bluetooth cars without Android Auto: **Keep the screen on in the car**. |
| **Speakers & TVs** | **Share Prism with a TV** and the Downloader code, **Control from a browser** (a remote in any browser on your Wi-Fi), **Available for handoff** |
| **Accounts & sharing** | Your Prism account, YouTube Music, **Keep Prism's playlists in your YouTube account**, **Bring your history**, Last.fm, Spotify, **Discord status**, and how shared links look |

### App

| Page | What you'll find there |
|---|---|
| **Guide** | Every tip by topic, with **Show me how**, and **First steps** again |
| **Language & region** | Prism's language and your content country |
| **Backup & about** | **Back up** and **Restore from a backup**, **Check for updates**, Support Prism and the Supporters list, open-source licenses, **Diagnostics** |

---

## 7. Looks

A Look keeps colors, fonts, icons, backgrounds, the player and the lyrics' look together. Pick one and everything changes at once; Undo puts it back.

- **Try one:** Settings → Looks. Pick from **Prism's Looks**, or **Community Looks** shared by other people.
- **Save yours:** change things the way you like, then **Save as a Look** on the Looks page.
- **Share it:** open your Look's **⋯ → Share**. Show the QR code, **Send as text** (a short code), or **Send as a file** (a `.prismlook` file, which can include its photos and font).
- **Get one from a friend:** **Settings → Looks → Get a Look**: **Scan a Look's QR code**, **Paste a Look code**, or **Open a Look file**. You see it first, then choose to try it or keep it.
- **Change by time of day:** **Day and night → Change Look by time of day**, at sunrise and sunset or at set times.
- **Share it with everyone:** **Add your Look** sends it to the [Looks gallery](https://github.com/Yigder/Prism/tree/main/themes) on GitHub.

---

## 8. Lyrics and Sing

- **The source order:** Settings → Lyrics & Sing → Sources and timing → **Source order**. Prism tries the sources from the top; hold one to move it.
- **Another source for one song:** in the player, **⋯ → Lyrics source**. To show a button for this right next to the lyrics, turn on **Lyrics source button**.
- **Lyrics a little early or late:**
  - One song: **⋯ → Lyrics timing**, then nudge them. This is kept for that song only.
  - Every song: **Lyrics earlier / later** on the Lyrics & Sing page.
- **Translations:** **Translate into** picks a language, and **Show only the translation** hides the original. **Romanize lyrics** shows how Korean, Japanese, Russian, Greek and other scripts sound. **Japanese kanji readings** is a small download.
- **Styles:** **Start from** picks one of six: Prism's own, Classic karaoke, Bold card, Glow, Typewriter, Calm. Then change anything you like.
- **Sing** takes the singer's voice out of the real song, on your phone. Tap the microphone under the lyrics. The first time, Prism downloads its voice separation (about 50 MB). On mobile data, Sing waits for Wi-Fi unless you allow it under **Use mobile data for**.
- **Score my singing (preview)** (new in 1.9.0, off by default) scores how close you are to the song's own voice. It asks for the microphone. Nothing is recorded or sent, and headphones give the fairest score.

---

## 9. Downloads and mobile data

- **Download** a song from its **⋯** menu, or a whole album or playlist with **Download all** on its page.
- **Download on Wi-Fi only** is on by default. On mobile data a download waits, with **Download now** to get that one song anyway.
- **Download liked songs automatically** is on by default.
- **Smart Downloads** (off by default) quietly downloads songs you're likely to play next, a little at a time, up to the space you set.
- **Data saver** and **Use mobile data for** decide what Prism does on mobile data: videos, Canvas, Sing, Smart Downloads and more.
- Everything is under **Settings → Downloads & data**, with **Manage downloads** for space.

---

## 10. TV, car, speakers and computer

### A TV (Android TV or Google TV)

- **Install it:** on the TV, install the free **Downloader** app and type code **8986606**. Or, on your phone, turn on **Settings → Speakers & TVs → Share Prism with a TV** and type the address it shows into Downloader.
- **Sign the TV in:** on the TV, choose **Sign in with your phone** and scan the QR code with your phone. Your account goes over your home network, encrypted. Discord and Last.fm stay on your phone.
- **Use your phone as a remote:** in the phone's player, tap the device button (**Play on**), find the TV under **Prism devices**, and tap **Remote**. **Bring my Prism** copies your history, likes and Prism playlists to the TV.

### Speakers and Chromecast

In the player, tap the device button (**Play on**) and pick a speaker or TV on your Wi-Fi: Chromecast, Google TV, Google speakers and groups, DLNA speakers and Sonos.

### The car

- **Android Auto:** Prism shows up like any music app. If it isn't in the list, open Android Auto's settings, tap the version number about 10 times, then in the **⋮** menu open **Developer settings** and turn on **Unknown sources**.
- **Lyrics in the car** are for passengers and for use while parked only. Turn them off in **Settings → Car**, or with the lyrics button on the car's player.
- **Folders in the car** picks which folders show and in what order.

### Other phones and browsers (Prism Connect)

- **Handoff:** on the phone or tablet you want to move the music to, turn on **Available for handoff** (Settings → Speakers & TVs). Then, on the one that's playing, **Play on** → **Prism devices** moves what's playing there. The first time, you type a short code.
- **A remote in any browser:** **Control from a browser** shows an address and a pairing code. Open it in a browser on the same Wi-Fi to play, search and see the queue and lyrics. Nothing goes through the internet.

### A computer (Prism for Windows, preview)

1. Download `Prism-Setup-1.9.0-preview.msi` from the [latest release](https://github.com/Yigder/Prism/releases/latest) and run it. The preview isn't signed yet, so Windows may warn you: choose **More info**, then **Run anyway**.
2. In Prism for Windows, open **Sign in**. A QR code appears.
3. Scan it with your phone's camera and open it in Prism. Tap **Pair**, then **Sign in**. You never type a password on the computer.

Your phone needs Prism 1.9.0 or newer, and both must be on the same network. You can also sign in with a backup file that includes **Accounts**.

---

## 11. Replay, Rewind and finding new music

- **Replay** (Library → Replay, or Home): your top songs, artists and genres for any time you pick, counted on your phone.
- **Rewind**: the story of your year, from 1 December. Past years stay open.
- **Swipe feed (preview)** (new in 1.9.0): turn it on in **Settings → Recommendations**, then find the card at the top of **Explore**. Songs new to you, each starting at its best part; swipe up for the next.
- **Skip AI-made songs** (new in 1.9.0): turn it on in **Settings → Recommendations**. AI artists are left out of radios, autoplay and mixes. A song you tap yourself always plays, and **Allow this artist** in an artist's menu brings one back.
- **Tune your radios:** Settings → Recommendations → familiar or new, hits or deep cuts, calm or energetic.

---

## 12. Getting help

- **Is playback working?** (Settings → Backup & about → Diagnostics) runs a quick check.
- **When something goes wrong:**
  1. Turn on **Keep a playback log** (Settings → Backup & about → Diagnostics).
  2. Do what goes wrong again. For a stutter, tap **Mark a stutter** in the player's ⋯ menu as you hear it.
  3. Tap **Share diagnostics** and attach the file to your report. Nothing is sent unless you share it.
- **Report a bug or ask for something:** [open an issue](https://github.com/Yigder/Prism/issues/new/choose). Say which Prism version you have (shown in Settings → Backup & about), your phone and Android version, whether you're signed in, and what you did. For playback problems, a link to the song helps.
- **Updates:** when there's a new version, a banner on Home says so; tap it to update. Your downloads, history and settings are kept. To look yourself: **Settings → Backup & about → Check for updates**.
- **Questions and chat:** [r/PrismMusicApp](https://www.reddit.com/r/PrismMusicApp/) on Reddit.
