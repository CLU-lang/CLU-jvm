# Wrong programs of several units

Each directory is a program as in `tests/units`: `src.clu` and the units in
`lib/` (`*.clu`, and `*.spc` for interfaces). A line with the comment
`% error` must get an error from an implementation that checks all units
together.

`expected.tsv` records what the reference implementation does with each case
when `scripts/pclu_run_units.sh` compiles and links it (`reject`: it does not
compile; `accept`: it compiles and links). It is written by
`scripts/unit_verdicts.py`. The reference implementation accepts three of the
cases, see `docs/pclu-notes.md`:

- `duplicate_module`: two units define the same module. Nothing is reported;
  which definition a caller gets depends on the order of the files.
- `start_up_in_library`: the same, for `start_up`.
- `interface_mismatch`: the specification file is not compared with the
  implementation; `pclu_run_units.sh` does not even read it.
