#!/usr/bin/env python3
"""Run the example programs of the book with clu-jvm and PCLU, and check or
record their output.

Usage:
  run_examples.py [--pclu CLUHOME] [--pclu64 CLUHOME] [--java JAVA]
                  [--jar JAR] [--record] [-j N] [FILE ...]
  run_examples.py --extract DIR

Without FILE, all programs in book/examples (*.clu) are run, except the
library units that a program names in its configuration (see "lib" below).

Every program is run with clu-jvm (JAR, by default target/clu-jvm.jar of
the repository, started with JAVA) and, if --pclu is given, compiled and
run with PCLU, whose installation directory (the one with exe/pclu and
exe/plink; the environment variable CLUHOME of PCLU) is CLUHOME.  For a
program with "int-bits: 64" PCLU is the 64-bit installation given with
--pclu64.  The standard output of the two must be the same.  The output of
a program, as the book shows it, is the standard output of clu-jvm followed
by its standard error (empty unless the program fails).  It is compared
with the recorded output NAME.out next to the program, or, with --record,
written there.  The recorded outputs are part of the book: the typeset text
shows them, so the book can be built without either implementation.

A program NAME.clu may have these files next to it:
  NAME.in    standard input for the program;
  NAME.cfg   lines "key: value" (lines that begin with # are comments):
               run: IMPLS          the implementations to run the program
                                   with, of clu-jvm and pclu (default both);
                                   if one is left out, a line "reason:"
                                   says why
               reason: TEXT        why an implementation is left out
               lib: NAMES          library units NAME.clu next to the
                                   program that it uses; they are given to
                                   clu-jvm with --lib and compiled with the
                                   program by PCLU, and are not run on
                                   their own
               args: ARGS          the arguments of the program (split at
                                   blanks)
               int-bits: 64        run with 64-bit integers (clu-jvm
                                   --int-bits=64, PCLU from --pclu64)
               files: NAMES        files next to the program that it reads;
                                   they are copied into the directory it
                                   runs in
               expect: compile-error   the program must not compile; the
                                   output is the error messages of clu-jvm
               expect: runtime-error   the program must stop with an exit
                                   status other than 0 (an unhandled
                                   exception: "failure: ...")

Every run happens in a new temporary directory that holds the program, its
library units, the equate files (*.equ) next to it and its "files", so the
messages name the files without a directory.

--extract DIR writes the listing of each program to DIR (same relative
path).  The listing is the whole program, or, if the program contains
lines "% begin excerpt" and "% end excerpt", only the lines between them
(several excerpts are separated by an empty line), with the common
indentation removed.  A named excerpt, between "% begin excerpt NAME" and
"% end excerpt", is written to a listing of its own, NAME after the name
of the program (calc.types.clu for the excerpt "types" of calc.clu), which
the text shows with the macro programpart (preamble.tex); several excerpts
with the same name are joined as above.  The marker lines never appear in
a listing.
"""
import argparse, concurrent.futures, difflib, os, re, shutil, subprocess, sys, tempfile

BOOK = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ROOT = os.path.dirname(BOOK)
EXAMPLES = os.path.join(BOOK, "examples")
JAR = os.path.join(ROOT, "target", "clu-jvm.jar")
TIMEOUT = 120
# The libraries of PCLU that a program may need, tried in this order.
PCLU_FLAGS = [[], ["-merge", "~CLU/lib/misc"], ["-merge", "~CLU/lib/misc", "-merge", "~CLU/lib/useful"]]


def config(path):
    cfg = {}
    p = path[:-4] + ".cfg"
    if os.path.exists(p):
        for line in open(p, encoding="utf-8"):
            if ":" in line and not line.lstrip().startswith("#"):
                k, v = line.split(":", 1)
                cfg[k.strip()] = v.strip()
    return cfg


def libs(path, cfg):
    return [os.path.join(os.path.dirname(path), n + ".clu") for n in cfg.get("lib", "").split()]


def all_examples():
    progs, units = [], set()
    for d, _, files in os.walk(EXAMPLES):
        for f in files:
            if f.endswith(".clu"):
                p = os.path.join(d, f)
                progs.append(p)
                units.update(libs(p, config(p)))
    return sorted(p for p in progs if p not in units)


def stdin_of(path):
    p = path[:-4] + ".in"
    return open(p, "rb").read() if os.path.exists(p) else b""


def stage(path, cfg):
    """A new temporary directory with the program, its library units, the
    equate files next to it and its "files"."""
    d = tempfile.mkdtemp(prefix="book-run-")
    src = os.path.dirname(path)
    names = [path] + libs(path, cfg)
    names += [os.path.join(src, f) for f in os.listdir(src) if f.endswith(".equ")]
    names += [os.path.join(src, f) for f in cfg.get("files", "").split()]
    for n in names:
        shutil.copy(n, d)
    return d


def clean(text, d):
    """The text with "\\n" as line end, without the line the JVM prints for
    JAVA_TOOL_OPTIONS and without the temporary directory."""
    text = text.replace("\r\n", "\n")
    text = "".join(l for l in text.splitlines(True) if not l.startswith("Picked up JAVA_TOOL_OPTIONS"))
    return text.replace(d + os.sep, "")


class Run:
    """What one implementation did: whether it behaved as the configuration
    expects, the output for the book, the standard output alone, and a
    message if it did not behave."""

    def __init__(self, ok, shown, out, message=""):
        self.ok, self.shown, self.out, self.message = ok, shown, out, message


def judge(cfg, compiled, rc, out, err):
    expect = cfg.get("expect", "")
    if expect == "compile-error":
        if compiled:
            return Run(False, out + err, out, "the program compiled")
        return Run(True, err, "")
    if not compiled:
        return Run(False, out + err, out, "the program does not compile")
    if expect == "runtime-error":
        if rc == 0:
            return Run(False, out + err, out, "the program did not fail")
        return Run(True, out + err, out)
    if rc != 0:
        return Run(False, out + err, out, f"exit status {rc}")
    return Run(True, out + err, out)


def run_clu_jvm(path, cfg, opts):
    d = stage(path, cfg)
    try:
        cmd = [opts.java, "-jar", opts.jar]
        if cfg.get("int-bits") == "64":
            cmd.append("--int-bits=64")
        for lib in libs(path, cfg):
            cmd += ["--lib", os.path.basename(lib)]
        cmd += [os.path.basename(path)] + cfg.get("args", "").split()
        p = subprocess.run(cmd, input=stdin_of(path), capture_output=True, cwd=d, timeout=TIMEOUT,
                           env=dict(os.environ, LC_ALL="C"))
        out, err = clean(p.stdout.decode("latin-1"), d), clean(p.stderr.decode("latin-1"), d)
        # Exit status 1: the program has errors; 2 and 3: wrong command line,
        # internal error.
        if p.returncode in (2, 3):
            return Run(False, out + err, out, f"clu-jvm exit status {p.returncode}")
        return judge(cfg, p.returncode != 1, p.returncode, out, err)
    finally:
        shutil.rmtree(d, ignore_errors=True)


def run_pclu(path, cfg, opts):
    home = opts.pclu64 if cfg.get("int-bits") == "64" else opts.pclu
    d = stage(path, cfg)
    try:
        names = [os.path.basename(l)[:-4] for l in libs(path, cfg)] + [os.path.basename(path)[:-4]]
        env = dict(os.environ, LC_ALL="C", CLUHOME=home)
        log = ""
        compiled = False
        for flags in PCLU_FLAGS:
            for n in names:
                if os.path.exists(os.path.join(d, n + ".o")):
                    os.remove(os.path.join(d, n + ".o"))
            c = subprocess.run([os.path.join(home, "exe", "pclu")] + flags + ["-spec"] + names
                               + ["-opt", "-compile"] + names, capture_output=True, cwd=d, env=env, timeout=TIMEOUT)
            log += c.stdout.decode("latin-1") + c.stderr.decode("latin-1")
            if c.returncode != 0 or not all(os.path.exists(os.path.join(d, n + ".o")) for n in names):
                continue
            c = subprocess.run([os.path.join(home, "exe", "plink"), "-opt", "-o", "prog"] + [n + ".o" for n in names],
                               capture_output=True, cwd=d, env=env, timeout=TIMEOUT)
            log += c.stdout.decode("latin-1") + c.stderr.decode("latin-1")
            if c.returncode == 0 and os.path.exists(os.path.join(d, "prog")):
                compiled = True
                break
        if not compiled:
            return judge(cfg, False, 1, "", log)
        p = subprocess.run([os.path.join(d, "prog")] + cfg.get("args", "").split(), input=stdin_of(path),
                           capture_output=True, cwd=d, timeout=TIMEOUT, env=env)
        return judge(cfg, True, p.returncode, clean(p.stdout.decode("latin-1"), d),
                     clean(p.stderr.decode("latin-1"), d))
    finally:
        shutil.rmtree(d, ignore_errors=True)


def check(path, opts):
    """(status, report) for one program: status is "ok", "recorded",
    "skipped" or "FAIL"."""
    cfg = config(path)
    impls = cfg.get("run", "clu-jvm pclu").split()
    name = os.path.relpath(path, EXAMPLES)
    report = []
    jvm = run_clu_jvm(path, cfg, opts) if "clu-jvm" in impls else None
    if jvm is not None and not jvm.ok:
        return "FAIL", f"{name}: clu-jvm: {jvm.message}\n{jvm.shown}"
    pclu = None
    if "pclu" in impls:
        home = opts.pclu64 if cfg.get("int-bits") == "64" else opts.pclu
        if home:
            pclu = run_pclu(path, cfg, opts)
            if not pclu.ok:
                return "FAIL", f"{name}: PCLU: {pclu.message}\n{pclu.shown}"
        else:
            report.append("PCLU not given")
    if jvm is None and pclu is None:
        return "skipped", f"{name}: no implementation to run it with"
    if jvm is not None and pclu is not None and cfg.get("expect") != "compile-error" and jvm.out != pclu.out:
        diff = "".join(difflib.unified_diff(jvm.out.splitlines(True), pclu.out.splitlines(True),
                                            "clu-jvm", "PCLU"))
        return "FAIL", f"{name}: the outputs of clu-jvm and PCLU differ\n{diff}"
    shown = (jvm or pclu).shown
    outfile = path[:-4] + ".out"
    if opts.record:
        with open(outfile, "w", encoding="latin-1", newline="\n") as f:
            f.write(shown)
        return "recorded", f"{name}: recorded" + (f" ({', '.join(report)})" if report else "")
    if not os.path.exists(outfile):
        return "FAIL", f"{name}: no recorded output {os.path.basename(outfile)} (use --record)"
    recorded = open(outfile, encoding="latin-1").read()
    if recorded != shown:
        diff = "".join(difflib.unified_diff(recorded.splitlines(True), shown.splitlines(True),
                                            "recorded", "now"))
        return "FAIL", f"{name}: the output differs from the recorded output\n{diff}"
    return "ok", f"{name}: ok" + (f" ({', '.join(report)})" if report else "")


MARK = re.compile(r"^\s*%\s*(begin|end)\s+excerpt\b\s*(\S*)\s*$")


def dedent(lines):
    width = min((len(l) - len(l.lstrip(" ")) for l in lines if l.strip()), default=0)
    return [l[width:] if l.strip() else "\n" for l in lines]


def extract(outdir):
    for d, _, files in os.walk(EXAMPLES):
        for f in sorted(files):
            if not f.endswith(".clu"):
                continue
            src = open(os.path.join(d, f), encoding="latin-1").read().splitlines(True)
            parts, current, inside = {}, None, False
            for line in src:
                m = MARK.match(line)
                if m and m.group(1) == "begin":
                    current, inside = m.group(2), True
                    parts.setdefault(current, []).append([])
                elif m:
                    inside = False
                elif inside:
                    parts[current][-1].append(line)
            target = os.path.join(outdir, os.path.relpath(d, EXAMPLES))
            os.makedirs(target, exist_ok=True)
            base = f[:-4]
            listings = {"": [[l for l in src if not MARK.match(l)]]}
            if "" in parts:
                listings[""] = parts[""]
            for k, v in parts.items():
                if k:
                    listings[k] = v
            for k, chunks in listings.items():
                text = "\n".join("".join(dedent(c)).rstrip("\n") + "\n" for c in chunks)
                name = base + ("." + k if k else "") + ".clu"
                with open(os.path.join(target, name), "w", encoding="latin-1", newline="\n") as out:
                    out.write(text)


def main():
    ap = argparse.ArgumentParser(description="Run the example programs of the book.")
    ap.add_argument("--pclu", help="the PCLU installation (CLUHOME) for 32-bit integers")
    ap.add_argument("--pclu64", help="the PCLU installation (CLUHOME) for 64-bit integers")
    ap.add_argument("--java", default="java", help="the java program (JDK 25 or later)")
    ap.add_argument("--jar", default=JAR, help="clu-jvm.jar")
    ap.add_argument("--record", action="store_true", help="write the outputs NAME.out")
    ap.add_argument("-j", type=int, default=2, help="programs run at the same time (default 2)")
    ap.add_argument("--extract", metavar="DIR", help="only write the listings to DIR")
    ap.add_argument("files", nargs="*")
    opts = ap.parse_args()
    if opts.extract:
        extract(opts.extract)
        return
    files = [os.path.abspath(f) for f in opts.files] or all_examples()
    counts = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, opts.j)) as pool:
        for status, report in pool.map(lambda f: check(f, opts), files):
            counts[status] = counts.get(status, 0) + 1
            print(report, flush=True)
    print(", ".join(f"{n} {s}" for s, n in sorted(counts.items())))
    sys.exit(1 if "FAIL" in counts else 0)


if __name__ == "__main__":
    main()
