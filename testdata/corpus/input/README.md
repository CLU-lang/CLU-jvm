# Input for corpus programs

`<task>/<unit>/` holds the input that `run_corpus.py` gives to a program that
reads standard input, the command line or a file of its own:

- `stdin.txt`: the bytes of standard input
- `args.txt`: the command line arguments, one per line
- `files/`: files that are copied into the working directory

The inputs were written for this harness; they are not from Rosetta Code.
