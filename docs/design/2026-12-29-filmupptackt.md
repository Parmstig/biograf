# Filmupptäckt på startsidan (2026-12-29)

Mål: startsidan ska föreslå något att se direkt, och visa nya och kommande titlar. Appen ska kunna delas, så inga nycklar och inga konton.

- **Toppen:** Tonight's Movie (ny osedd film varje dag, ingen upprepas förrän alla visats) och Next Episode (serien man såg senast, annars den senast tillagda osedda). Vänster/höger byter sida. Båda sparas, så att de visas direkt vid start.
- **Rader:** Recently Added, Continue Watching (utom avsnittet som redan står i toppen), Hot Right Now, Upcoming Movies.
- **Hot Right Now:** premiär de senaste 6 månaderna, inte i biblioteket, IMDb minst 6,5 med minst 2 000 röster, mest lästa på Wikipedia först. Upp till 8 filmer och 8 serier.
- **Upcoming Movies:** premiärdatum efter i dag, mest lästa först. (Bevakning och premiärnotis togs bort på Tonys önskemål.)
- **Bakgrundsbilder** laddas bara i toppen på startsidan och på egna titlars detaljsidor.
- **Avsnitt** visas utan bilder.

## Källor
| Källa | Ger |
|---|---|
| Wikipedia (kategorier, faktaruta, läsningar) | titlar, premiärdatum, affisch, text, popularitet |
| Wikidata | IMDb-id, Rotten Tomatoes |
| IMDb title.ratings.tsv.gz | betyg och röster |

Högst en hämtning per dygn (nytt försök efter 5 minuter om den misslyckas; varje lista sparas så fort den är klar, och startsidan visar vad som händer), cirka 1,5 s mellan frågorna, och appen väntar när servern svarar 429 med Retry-After. Det tar 2-3 minuter i bakgrunden.

Valdes bort: TMDb och Trakt (kräver nyckel), skrapning av IMDb (förbjudet), IMDb title.basics (233 MB och bara årtal).
