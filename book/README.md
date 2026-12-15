# Programming in CLU

An introduction to the programming language CLU for programmers who know a
language such as Java or C#. The book covers the whole language and its
library, so that it is all one needs to program in CLU. It is dedicated to
the public domain under CC0 1.0.

## Building

The book is built on Linux with XeLaTeX (TeX Live, with the KOMA-Script,
listings and tcolorbox packages), latexmk, pandoc 3 and Python 3:

```
./build.sh            # build/book.pdf and build/html/
./build.sh pdf        # build/book.pdf only
./build.sh html       # build/html/ only
./build.sh gray       # build/book-gray.pdf: all colors as gray
```

The PDF uses the fonts Latin Modern and DejaVu Sans Mono. `pagebreaks.tex`
keeps short listings and their outputs on one page and headings off the foot
of a page; only the PDF reads it.

## Examples

Every program in the book is a file in `examples/` and is run when the book
is checked; the outputs that the book shows are the recorded outputs
`examples/*/*.out`. Building the book does not run the programs.

```
python3 tools/run_examples.py --pclu /path/to/pclu            # check
python3 tools/run_examples.py --pclu /path/to/pclu --record   # record
```

Each program runs with clu-jvm (`../target/clu-jvm.jar`, built with
`./mvnw package` in the repository) and, with `--pclu`, with PCLU; the two
must give the same output. `tools/run_examples.py --help` and the comment at
its top describe the options and the configuration files `NAME.cfg`.

The test `BookConsistencyTest` of the implementation runs the examples with
the interpreter and compares them with the recorded outputs. It also checks
that Appendix B describes every operation of the library, and that the word
lists of the listing style (`preamble.tex`) agree with the reserved words,
the bundled library and the VS Code grammar.

## Conventions

- US English. Terms are introduced with `\term{...}`, which puts them in
  the index. Other index entries follow the heading of the section that
  explains the subject; code is indexed as `\index{name@\texttt{name}}`,
  operations as subentries of their type. In Appendix B every type,
  operation and routine is indexed at the start of its description.
- Programs put `end` in the column of the line that opens the construct.
- Boxes: `pitfall` for mistakes that are easy to make, `comparison` for
  comparisons with other languages, `implnote` for notes on the
  implementations.
- Chapter labels begin with `ch-`, appendix labels with `app-` (the HTML
  version letters the appendices by their labels).

`outline.md` is the working outline; `notes.md` collects differences between
the implementations and the Reference Manual found while writing.
