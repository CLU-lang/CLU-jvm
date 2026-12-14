# Corpus

## rosetta/

All pages of [Category:CLU](https://rosettacode.org/wiki/Category:CLU) on
Rosetta Code, fetched with `scripts/fetch_rosetta.py` on 2026-12-13.

Per task directory:

- `task.txt`: page title and URL
- `section.wiki`: wikitext of the CLU section
- `progN.clu`: the code blocks, in page order. A block that defines
  `start_up` is a program; blocks without it are helper modules that
  `run_corpus.py` appends to every program of the same task.
- `expectedN.txt`: the `<pre>` output blocks, in page order

Content from Rosetta Code is available under the
[GNU Free Documentation License 1.3](https://www.gnu.org/licenses/fdl-1.3.html)
unless otherwise noted on the page. The authors are listed in the page
histories on rosettacode.org.

## data/

- `unixdict.txt`: the word list that many Rosetta Code tasks read from the
  current directory. Source:
  `https://web.archive.org/web/2023id_/http://wiki.puzzlers.org/pub/wordlists/unixdict.txt`,
  25104 lines, SHA-256
  `c3c2872e59c307d7e429a6a90c6d3be90746a36bee03389058d0214aa38973bc`.
