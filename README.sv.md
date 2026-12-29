# Biograf

[English](README.md)

![Startsidan](docs/images/home.jpg)

En Android TV-app för Zidoo-spelare med Home Theater 5. Den visar spelarens film- och seriebibliotek och startar uppspelningen i Zidoos egen spelare.

- Startsida med Tonight's Movie, Next Episode, Recently Added, Continue Watching, Hot Right Now och Upcoming Movies
- Väggar för filmer, samlingar och serier, och musik
- Betyg från IMDb och Rotten Tomatoes
- Inga API-nycklar och inga konton

Utvecklad mot UHD3000 med HT 5.0.68. Appen pratar med spelaren på `127.0.0.1:9529`, så den ska köras på själva spelaren.

> **Obs:** filmerna, serierna och bilderna i skärmbilderna är mockup-data och visar bara hur appen ser ut. Biograf innehåller inga egna filmer, serier eller bilder, utan visar det som finns i ditt bibliotek.

| | |
|---|---|
| ![Hot Right Now och Upcoming Movies](docs/images/discover.jpg) | ![Filmväggen](docs/images/movies.jpg) |
| ![Detaljsida för en film](docs/images/movie.jpg) | ![Detaljsida för en serie](docs/images/series.jpg) |

## Installera

Hämta `ZidooTV.apk` från [senaste versionen](https://github.com/Parmstig/biograf/releases/latest), och installera den så här:

1. Slå på spelaren och leta upp dess IP-adress, till exempel under **Quick Settings → Other → About**. Menyerna kan skilja mellan modeller.
2. Öppna `http://<spelarens IP>:18888` på en dator i samma nätverk. Det är spelarens egen sida **Web Install**.
3. Klicka på knappen i mitten (**选择Apk文件** betyder "Välj APK-fil") och välj `ZidooTV.apk`.
4. Spelaren installerar appen när filen är uppladdad. Godkänn på tv:n om den frågar, och öppna sedan **Biograf** bland apparna.

![Spelarens sida Web Install](docs/images/web-install.jpg)

Öppnas inte sidan kan du lägga filen på en USB-sticka eller nätverksmapp och öppna den i spelarens filhanterare. Uppdatera genom att installera den nya filen ovanpå den gamla.

## Bygga

Kräver bara Docker.

```
./build.sh   # bygger dist/ZidooTV.apk
./test.sh    # kör testerna
```

Första bygget skapar en egen signeringsnyckel i `keystore/`. Spara den: utan samma nyckel går appen inte att uppdatera, bara att installera om.

## Källor

Nya och kommande titlar, texter och affischer kommer från Wikipedia och Wikidata. IMDb-betygen kommer från [IMDb:s datafiler](https://developer.imdb.com/non-commercial-datasets/) för icke-kommersiellt bruk. Appen har ingen koppling till Zidoo, IMDb, Rotten Tomatoes eller Wikipedia.

## Licens

[MIT](LICENSE). Den gäller koden, inte affischerna, texterna och betygen som appen hämtar.
