# Film discovery on the start page (2026-12-29)

Goal: the start page should suggest something to watch right away, and show new and upcoming titles. The app should be easy to share, so no keys and no accounts.

- **Header:** Tonight's Movie (a new unwatched movie every day, none repeated until all have been shown) and Next Episode (the series watched last, otherwise the most recently added unwatched one). Left/right switches side. Both are saved, so they show at once on start.
- **Rows:** Recently Added, Continue Watching (except the episode already in the header), Hot Right Now, Upcoming Movies.
- **Hot Right Now:** premiered in the last 6 months, not in the library, IMDb at least 6.5 with at least 2,000 votes, most read on Wikipedia first. Up to 8 movies and 8 series.
- **Upcoming Movies:** premiere date after today, most read first.
- **Backdrops** are only loaded in the start page's header and on the detail pages of titles you own.
- **Episodes** are shown without pictures.

## Sources
| Source | Gives |
|---|---|
| Wikipedia (categories, infobox, page views) | titles, premiere dates, poster, text, popularity |
| Wikidata | IMDb id, Rotten Tomatoes |
| IMDb title.ratings.tsv.gz | ratings and votes |

At most one fetch a day (a new attempt after 5 minutes if it fails; each list is saved as soon as it is done, and the start page shows what is going on), about 1.5 s between requests, and the app waits when the server answers 429 with Retry-After. It takes a few minutes in the background.

Rejected: TMDb and Trakt (need a key), scraping IMDb (not allowed), IMDb title.basics (233 MB and only the year).
