# Biograf

[English](README.md)

![Startsidan](docs/images/home.jpg)

En Android TV-app för Zidoo-spelare med Home Theater 5. Den visar spelarens film- och seriebibliotek och startar uppspelningen i Zidoos egen spelare.

- Startsida med Tonight's Movie, Next Episode, Recently Added, Continue Watching, Hot Right Now och Upcoming Movies
- Väggar för filmer, samlingar och serier, och musik
- Betyg från IMDb och Rotten Tomatoes
- Inga API-nycklar och inga konton

Utvecklad mot UHD3000 med HT 5.0.68. Appen pratar med spelaren på `127.0.0.1:9529`, så den ska köras på själva spelaren.

| | |
|---|---|
| ![Hot Right Now och Upcoming Movies](docs/images/discover.jpg) | ![Filmväggen](docs/images/movies.jpg) |
| ![Detaljsida för en film](docs/images/movie.jpg) | ![Detaljsida för en serie](docs/images/series.jpg) |

## Installera

Hämta `ZidooTV.apk` från [senaste versionen](https://github.com/Parmstig/biograf/releases/latest), kopiera den till spelaren och öppna den i spelarens filhanterare.

## Bygga

Kräver bara Docker.

```
./bygg.sh    # bygger dist/ZidooTV.apk
./testa.sh   # kör testerna
```

Första bygget skapar en egen signeringsnyckel i `keystore/`. Spara den: utan samma nyckel går appen inte att uppdatera, bara att installera om.

## Källor

Nya och kommande titlar, texter och affischer kommer från Wikipedia och Wikidata. IMDb-betygen kommer från [IMDb:s datafiler](https://developer.imdb.com/non-commercial-datasets/) för icke-kommersiellt bruk. Appen har ingen koppling till Zidoo, IMDb, Rotten Tomatoes eller Wikipedia.

## Licens

[MIT](LICENSE). Den gäller koden, inte affischerna, texterna och betygen som appen hämtar.
