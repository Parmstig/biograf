# Biograf

[Svenska](README.sv.md)

**A cinematic home screen for your Zidoo media player.**

Biograf ("cinema" in Swedish) is an Android TV app for Zidoo players running Home Theater 5. It reads the library already on your player, presents it like a streaming service, and starts playback in Zidoo's own player.

No API keys. No accounts. Nothing to set up.

![The start page](docs/images/home.jpg)

## What it does

- **Tonight's Movie** suggests one unwatched film from your library each day, and repeats none until all of them have had their turn.
- **Next Episode** takes you straight to the next unwatched episode of the series you watched last.
- **Recently Added** and **Continue Watching** show what is new and what you have started.
- **Hot Right Now** lists popular, well-rated releases from the last six months that you don't already have.
- **Upcoming Movies** shows the most anticipated films that haven't premiered yet, with their dates.
- **Ratings** come from IMDb and Rotten Tomatoes, with the Rotten Tomatoes critics' consensus where there is one.
- **Watched status** is checked against the details of each title, because the player's own list is not always right.
- **Music** has its own section with a built-in player.

The app's interface is in English.

## Screenshots

> **Note:** The movies, series and artwork in the screenshots are mockup data, there only to show what the app looks like. Biograf comes with no films, series or artwork of its own: it shows what is in your library.

**Hot Right Now and Upcoming Movies**

![New and upcoming titles](docs/images/discover.jpg)

**Your movies**

![The movie wall](docs/images/movies.jpg)

**Movie details**

![A movie page with ratings, formats and cast](docs/images/movie.jpg)

**Series and episodes**

![A series page with its episodes](docs/images/series.jpg)

**A title you don't have yet**

![A page about a new film](docs/images/new-title.jpg)

## Requirements

- A Zidoo player with Home Theater 5 and a scanned library. Developed on a UHD3000 with HT 5.0.68; other models and versions are untested.
- An internet connection for ratings, Hot Right Now and Upcoming Movies. The library works without it.

Biograf talks to the player at `127.0.0.1:9529`, so it has to run on the player itself.

## Install

You only need the APK file. There is nothing to build.

### From a web browser

1. Download `ZidooTV.apk` from the [latest release](https://github.com/Parmstig/biograf/releases/latest) to your computer.
2. Turn the player on and find its IP address, for example under **Quick Settings → Other → About**. The menus may differ between models.
3. On a computer in the same network, open `http://<player IP>:18888`, for example `http://192.168.1.50:18888`. This is the player's own **Web Install** page.
4. Click the button in the middle. It may be in Chinese: **选择Apk文件** means "Choose APK file". Pick `ZidooTV.apk`.
5. The player installs the app once the upload is done. If the TV asks you to confirm, do so with the remote.
6. Open **Biograf** among the apps on the player.

![The player's Web Install page](docs/images/web-install.jpg)

Your browser may say the page is "not secure". That is because the player's page uses plain `http` inside your own network.

### From a USB stick or network share

If the Web Install page doesn't open, copy `ZidooTV.apk` to a USB stick or a network share, then open it in the player's file manager.

### Updating

Install the new APK the same way, on top of the old one. Don't uninstall first, or the app's saved data is lost.

### First start

The first time you open the app, Hot Right Now and Upcoming Movies take a few minutes to appear. After that they are saved on the player and refreshed at most once a day.

## Build it yourself

You only need Docker.

```
./build.sh   # builds dist/ZidooTV.apk
./test.sh    # runs the tests
```

The first build creates your own signing key in `keystore/`. Keep it: without the same key you can't update the app, only uninstall it and start over. For the same reason, an APK you built can't replace one from the releases page without uninstalling first.

## How it is built

Plain Kotlin and classic Android views, with no Gradle and no third-party libraries besides the Kotlin standard library. The player's graphics chip is modest, so the walls are drawn by hand to keep scrolling light. The APK is about 160 kB.

## Sources and credits

- New and upcoming titles, descriptions and posters: [Wikipedia](https://en.wikipedia.org) and [Wikidata](https://www.wikidata.org). Wikipedia's text is available under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/).
- IMDb ratings: information courtesy of [IMDb](https://www.imdb.com). Used with permission. From the [non-commercial datasets](https://developer.imdb.com/non-commercial-datasets/), for personal and non-commercial use.
- Posters and stills in the screenshots belong to their respective owners.

## License

[MIT](LICENSE). It covers the code in this repository, not the posters, texts and ratings the app fetches.

Biograf is an independent hobby project. It is not affiliated with Zidoo, IMDb, Rotten Tomatoes or Wikipedia.
