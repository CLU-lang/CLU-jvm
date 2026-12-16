% Interface specifications of the built-in types and of the library routines
% that are implemented in Java.
%
% A routine in this file has a heading and no body. The built-in types that
% are reserved words are specified by clusters with a trailing underscore:
% int_ specifies int, array_ specifies array[t], and so on. The selector types
% (record, struct, oneof, variant) and proctype/itertype are not specified
% here; their operations depend on the selectors.
%
% The specifications of the basic types are derived from the file
% cmpclu/basic.types of the Portable CLU compiler:
%
%   Copyright Massachusetts Institute of Technology 1989, 1995
%
%   Permission to use, copy, modify, and distribute this program
%   for any purpose and without fee is hereby granted, provided
%   that this copyright and permission notice appear on all copies
%   and supporting documentation, the name of M.I.T. not be used
%   in advertising or publicity pertaining to distribution of the
%   program without specific prior permission, and notice be given
%   in supporting documentation that copying and distribution is
%   by permission of M.I.T.  M.I.T. makes no representations about
%   the suitability of this software for any purpose.  It is pro-
%   vided "as is" without express or implied warranty.

equal_set = {t | t has equal: proctype (t, t) returns (bool)}
similar_set = {t | t has similar: proctype (t, t) returns (bool)}
copy_set = {t | t has copy: proctype (t) returns (t)}
print_set = {t | t has print: proctype (t, pstream)}
encode_set = {t | t has encode: proctype (t, istream) signals (not_possible(string))}
decode_set = {t | t has decode: proctype (istream) returns (t) signals (end_of_file, not_possible(string))}

null_ = cluster is equal, similar, copy, print, encode, decode
    rep = null
    equal = proc (n1, n2: null) returns (bool) end equal
    similar = proc (n1, n2: null) returns (bool) end similar
    copy = proc (n: null) returns (null) end copy
    print = proc (n: null, ps: pstream) end print
    encode = proc (n: null, ist: istream) signals (not_possible(string)) end encode
    decode = proc (ist: istream) returns (null) signals (end_of_file, not_possible(string)) end decode
    end null_

bool_ = cluster is and, or, not, equal, similar, copy, print, encode, decode
    rep = bool
    and = proc (b1, b2: bool) returns (bool) end and
    or = proc (b1, b2: bool) returns (bool) end or
    not = proc (b: bool) returns (bool) end not
    equal = proc (b1, b2: bool) returns (bool) end equal
    similar = proc (b1, b2: bool) returns (bool) end similar
    copy = proc (b: bool) returns (bool) end copy
    print = proc (b: bool, ps: pstream) end print
    encode = proc (b: bool, ist: istream) signals (not_possible(string)) end encode
    decode = proc (ist: istream) returns (bool) signals (end_of_file, not_possible(string)) end decode
    end bool_

int_ = cluster is add, sub, mul, minus, div, power, mod, abs, min, max, from_to_by, from_to,
        parse, unparse, lt, le, ge, gt, equal, similar, copy, print, encode, decode
    rep = int
    add = proc (i1, i2: int) returns (int) signals (overflow) end add
    sub = proc (i1, i2: int) returns (int) signals (overflow) end sub
    mul = proc (i1, i2: int) returns (int) signals (overflow) end mul
    minus = proc (i: int) returns (int) signals (overflow) end minus
    div = proc (num, den: int) returns (int) signals (zero_divide, overflow) end div
    power = proc (i, exp: int) returns (int) signals (negative_exponent, overflow) end power
    mod = proc (i, base: int) returns (int) signals (zero_divide, overflow) end mod
    abs = proc (i: int) returns (int) signals (overflow) end abs
    min = proc (i1, i2: int) returns (int) end min
    max = proc (i1, i2: int) returns (int) end max
    from_to_by = iter (from_, to_, by_: int) yields (int) end from_to_by
    from_to = iter (from_, to_: int) yields (int) end from_to
    parse = proc (s: string) returns (int) signals (bad_format, overflow) end parse
    unparse = proc (i: int) returns (string) end unparse
    lt = proc (i1, i2: int) returns (bool) end lt
    le = proc (i1, i2: int) returns (bool) end le
    ge = proc (i1, i2: int) returns (bool) end ge
    gt = proc (i1, i2: int) returns (bool) end gt
    equal = proc (i1, i2: int) returns (bool) end equal
    similar = proc (i1, i2: int) returns (bool) end similar
    copy = proc (i: int) returns (int) end copy
    print = proc (i: int, ps: pstream) end print
    encode = proc (i: int, ist: istream) signals (not_possible(string)) end encode
    decode = proc (ist: istream) returns (int) signals (end_of_file, not_possible(string)) end decode
    end int_

real_ = cluster is add, sub, mul, div, minus, power, abs, min, max, i2r, r2i, trunc, parse,
        unparse, exponent, mantissa, lt, le, ge, gt, equal, similar, copy, print, encode, decode
    rep = real
    add = proc (r1, r2: real) returns (real) signals (overflow, underflow) end add
    sub = proc (r1, r2: real) returns (real) signals (overflow, underflow) end sub
    mul = proc (r1, r2: real) returns (real) signals (overflow, underflow) end mul
    div = proc (r1, r2: real) returns (real) signals (zero_divide, overflow, underflow) end div
    minus = proc (r: real) returns (real) end minus
    power = proc (r1, r2: real) returns (real) signals (zero_divide, complex_result, overflow, underflow) end power
    abs = proc (r: real) returns (real) end abs
    min = proc (r1, r2: real) returns (real) end min
    max = proc (r1, r2: real) returns (real) end max
    i2r = proc (i: int) returns (real) signals (overflow) end i2r
    r2i = proc (r: real) returns (int) signals (overflow) end r2i
    trunc = proc (r: real) returns (int) signals (overflow) end trunc
    parse = proc (s: string) returns (real) signals (bad_format, overflow, underflow) end parse
    unparse = proc (r: real) returns (string) end unparse
    exponent = proc (r: real) returns (int) signals (undefined) end exponent
    mantissa = proc (r: real) returns (real) end mantissa
    lt = proc (r1, r2: real) returns (bool) end lt
    le = proc (r1, r2: real) returns (bool) end le
    ge = proc (r1, r2: real) returns (bool) end ge
    gt = proc (r1, r2: real) returns (bool) end gt
    equal = proc (r1, r2: real) returns (bool) end equal
    similar = proc (r1, r2: real) returns (bool) end similar
    copy = proc (r: real) returns (real) end copy
    print = proc (r: real, ps: pstream) end print
    encode = proc (r: real, ist: istream) signals (not_possible(string)) end encode
    decode = proc (ist: istream) returns (real) signals (end_of_file, not_possible(string)) end decode
    end real_

char_ = cluster is i2c, c2i, lt, le, ge, gt, equal, similar, copy, print, encode, decode
    rep = char
    i2c = proc (i: int) returns (char) signals (illegal_char) end i2c
    c2i = proc (c: char) returns (int) end c2i
    lt = proc (c1, c2: char) returns (bool) end lt
    le = proc (c1, c2: char) returns (bool) end le
    ge = proc (c1, c2: char) returns (bool) end ge
    gt = proc (c1, c2: char) returns (bool) end gt
    equal = proc (c1, c2: char) returns (bool) end equal
    similar = proc (c1, c2: char) returns (bool) end similar
    copy = proc (c: char) returns (char) end copy
    print = proc (c: char, ps: pstream) end print
    encode = proc (c: char, ist: istream) signals (not_possible(string)) end encode
    decode = proc (ist: istream) returns (char) signals (end_of_file, not_possible(string)) end decode
    end char_

string_ = cluster is size, indexs, indexc, c2s, concat, append, fetch, empty, substr, rest,
        s2ac, ac2s, s2sc, sc2s, chars, lt, le, ge, gt, equal, similar, copy, print, encode, decode
    rep = string
    size = proc (s: string) returns (int) end size
    indexs = proc (find, s: string) returns (int) end indexs
    indexc = proc (find: char, s: string) returns (int) end indexc
    c2s = proc (c: char) returns (string) end c2s
    concat = proc (s1, s2: string) returns (string) end concat
    append = proc (s: string, c: char) returns (string) end append
    fetch = proc (s: string, index: int) returns (char) signals (bounds) end fetch
    empty = proc (s: string) returns (bool) end empty
    substr = proc (s: string, start, length: int) returns (string) signals (bounds, negative_size) end substr
    rest = proc (s: string, start: int) returns (string) signals (bounds) end rest
    s2ac = proc (s: string) returns (array[char]) end s2ac
    ac2s = proc (a: array[char]) returns (string) end ac2s
    s2sc = proc (s: string) returns (sequence[char]) end s2sc
    sc2s = proc (q: sequence[char]) returns (string) end sc2s
    chars = iter (s: string) yields (char) end chars
    lt = proc (s1, s2: string) returns (bool) end lt
    le = proc (s1, s2: string) returns (bool) end le
    ge = proc (s1, s2: string) returns (bool) end ge
    gt = proc (s1, s2: string) returns (bool) end gt
    equal = proc (s1, s2: string) returns (bool) end equal
    similar = proc (s1, s2: string) returns (bool) end similar
    copy = proc (s: string) returns (string) end copy
    print = proc (s: string, ps: pstream) end print
    encode = proc (s: string, ist: istream) signals (not_possible(string)) end encode
    decode = proc (ist: istream) returns (string) signals (end_of_file, not_possible(string)) end decode
    end string_

array_ = cluster [t: type] is create, new, predict, cons, cons2, empty, low, high, size,
        set_low, trim, fill, fill_copy, fetch, bottom, top, store, addh, addl, remh, reml,
        elements, indexes, equal, similar, similar1, copy, copy1, print, encode, decode
    rep = array[t]
    at = array[t]
    create = proc (low_: int) returns (at) end create
    new = proc () returns (at) end new
    predict = proc (low_, size_: int) returns (at) end predict
    cons = proc (q: sequence[t]) returns (at) end cons
    cons2 = proc (low_: int, q: sequence[t]) returns (at) end cons2
    empty = proc (a: at) returns (bool) end empty
    low = proc (a: at) returns (int) end low
    high = proc (a: at) returns (int) end high
    size = proc (a: at) returns (int) end size
    set_low = proc (a: at, low_: int) end set_low
    trim = proc (a: at, low_, size_: int) signals (bounds, negative_size) end trim
    fill = proc (low_, size_: int, elt: t) returns (at) signals (negative_size) end fill
    fill_copy = proc (low_, size_: int, elt: t) returns (at) signals (negative_size) where t in copy_set end fill_copy
    fetch = proc (a: at, index: int) returns (t) signals (bounds) end fetch
    bottom = proc (a: at) returns (t) signals (bounds) end bottom
    top = proc (a: at) returns (t) signals (bounds) end top
    store = proc (a: at, index: int, elt: t) signals (bounds) end store
    addh = proc (a: at, elt: t) end addh
    addl = proc (a: at, elt: t) end addl
    remh = proc (a: at) returns (t) signals (bounds) end remh
    reml = proc (a: at) returns (t) signals (bounds) end reml
    elements = iter (a: at) yields (t) end elements
    indexes = iter (a: at) yields (int) end indexes
    equal = proc (a1, a2: at) returns (bool) end equal
    similar = proc (a1, a2: at) returns (bool) where t in similar_set end similar
    similar1 = proc (a1, a2: at) returns (bool) where t in equal_set end similar1
    copy = proc (a: at) returns (at) where t in copy_set end copy
    copy1 = proc (a: at) returns (at) end copy1
    print = proc (a: at, ps: pstream) where t in print_set end print
    encode = proc (a: at, ist: istream) signals (not_possible(string)) where t in encode_set end encode
    decode = proc (ist: istream) returns (at) signals (end_of_file, not_possible(string)) where t in decode_set end decode
    end array_

sequence_ = cluster [t: type] is new, cons, e2s, size, subseq, fill, fill_copy, fetch,
        bottom, top, replace, addh, addl, remh, reml, concat, a2s, s2a, empty, elements,
        indexes, equal, similar, copy, print, encode, decode
    rep = any
    seq = sequence[t]
    new = proc () returns (seq) end new
    cons = proc (x: seq) returns (seq) end cons
    e2s = proc (x: t) returns (seq) end e2s
    size = proc (s: seq) returns (int) end size
    subseq = proc (s: seq, start: int, length: int) returns (seq) signals (bounds, negative_size) end subseq
    fill = proc (length: int, x: t) returns (seq) signals (negative_size) end fill
    fill_copy = proc (length: int, x: t) returns (seq) signals (negative_size) where t has copy: proctype (t) returns (t) end fill_copy
    fetch = proc (s: seq, i: int) returns (t) signals (bounds) end fetch
    bottom = proc (s: seq) returns (t) signals (bounds) end bottom
    top = proc (s: seq) returns (t) signals (bounds) end top
    replace = proc (s: seq, i: int, x: t) returns (seq) signals (bounds) end replace
    addh = proc (s: seq, x: t) returns (seq) end addh
    addl = proc (s: seq, x: t) returns (seq) end addl
    remh = proc (s: seq) returns (seq) signals (bounds) end remh
    reml = proc (s: seq) returns (seq) signals (bounds) end reml
    concat = proc (s1, s2: seq) returns (seq) end concat
    a2s = proc (a: array[t]) returns (seq) end a2s
    s2a = proc (s: seq) returns (array[t]) end s2a
    empty = proc (s: seq) returns (bool) end empty
    elements = iter (s: seq) yields (t) end elements
    indexes = iter (s: seq) yields (int) end indexes
    equal = proc (s1, s2: seq) returns (bool) where t has equal: proctype (t, t) returns (bool) end equal
    similar = proc (s1, s2: seq) returns (bool) where t has similar: proctype (t, t) returns (bool) end similar
    copy = proc (s: seq) returns (seq) where t has copy: proctype (t) returns (t) end copy
    print = proc (s: seq, ps: pstream) where t in print_set end print
    encode = proc (s: seq, ist: istream) signals (not_possible(string)) where t in encode_set end encode
    decode = proc (ist: istream) returns (seq) signals (end_of_file, not_possible(string)) where t in decode_set end decode
    end sequence_

delete_file = proc (fn: file_name) signals (not_possible(string)) end delete_file
rename_file = proc (from, to: file_name) signals (not_possible(string)) end rename_file
working_dir = proc () returns (string) end working_dir
set_working_dir = proc (d: string) signals (bad_format) end set_working_dir

now = proc () returns (date) end now
user_name = proc () returns (string) end user_name

% binary streams for encode and decode (see org.clu.rt.CluIstream for the file format)
istream = cluster is open, can_read, can_write, empty, reset, flush, get_date, set_date,
        get_name, close, abort, is_closed, equal, similar, copy
    rep = any
    open = proc (f: file_name, access: string) returns (istream) signals (not_possible(string)) end open
    can_read = proc (ist: istream) returns (bool) end can_read
    can_write = proc (ist: istream) returns (bool) end can_write
    empty = proc (ist: istream) returns (bool) signals (not_possible(string)) end empty
    reset = proc (ist: istream) signals (not_possible(string)) end reset
    flush = proc (ist: istream) signals (not_possible(string)) end flush
    get_date = proc (ist: istream) returns (date) signals (not_possible(string)) end get_date
    set_date = proc (ist: istream) signals (not_possible(string)) end set_date
    get_name = proc (ist: istream) returns (file_name) signals (not_possible(string)) end get_name
    close = proc (ist: istream) signals (not_possible(string)) end close
    abort = proc (ist: istream) end abort
    is_closed = proc (ist: istream) returns (bool) end is_closed
    equal = proc (ist1, ist2: istream) returns (bool) end equal
    similar = proc (ist1, ist2: istream) returns (bool) end similar
    copy = proc (ist: istream) returns (istream) end copy
    end istream

stream = cluster is open, primary_input, primary_output, error_output, add_script,
        rem_script, unscript, scripts, can_read, can_write, getc, peekc, pending, empty, putc,
        putc_image, getc_image, get_lineno, set_lineno, reset, flush, get_line_length,
        get_page_length, get_date, set_date, get_name, close, abort, is_closed, is_terminal,
        getl, putl, gets, gets_image, puts, puts_image, putzero, putleft, putright,
        putspace, create_input, create_output, get_contents, getbuf, display,
        modify_display, get_prompt, set_prompt, get_rescan, set_rescan, get_input_buffered,
        set_input_buffered, get_output_buffered, set_output_buffered, get_eof_flag,
        set_eof_flag, equal, similar, copy, _reset, _close_all, _open_streams, print
    rep = any
    open = proc (f: file_name, access: string) returns (stream) signals (not_possible(string)) end open
    primary_input = proc () returns (stream) end primary_input
    primary_output = proc () returns (stream) end primary_output
    error_output = proc () returns (stream) end error_output
    add_script = proc (st1, st2: stream) signals (script_failed) end add_script
    rem_script = proc (st1, st2: stream) end rem_script
    unscript = proc (st: stream) end unscript
    scripts = iter (st: stream) yields (stream) end scripts
    can_read = proc (st: stream) returns (bool) end can_read
    can_write = proc (st: stream) returns (bool) end can_write
    getc = proc (st: stream) returns (char) signals (end_of_file, not_possible(string)) end getc
    peekc = proc (st: stream) returns (char) signals (end_of_file, not_possible(string)) end peekc
    pending = proc (st: stream) returns (bool) signals (not_possible(string)) end pending
    empty = proc (st: stream) returns (bool) signals (not_possible(string)) end empty
    putc = proc (st: stream, c: char) signals (not_possible(string)) end putc
    putc_image = proc (st: stream, c: char) signals (not_possible(string)) end putc_image
    getc_image = proc (st: stream) returns (char) signals (end_of_file, not_possible(string)) end getc_image
    get_lineno = proc (st: stream) returns (int) signals (not_possible(string)) end get_lineno
    set_lineno = proc (st: stream, ln: int) signals(not_possible(string)) end set_lineno
    reset = proc (st: stream) signals (not_possible(string)) end reset
    flush = proc (st: stream) signals (not_possible(string)) end flush
    get_line_length = proc (st: stream) returns (int) signals (no_limit) end get_line_length
    get_page_length = proc (st: stream) returns (int) signals (no_limit) end get_page_length
    get_date = proc (st: stream) returns (date) signals (not_possible(string)) end get_date
    set_date = proc (st: stream, new_date: date) signals (not_possible(string)) end set_date
    get_name = proc (st: stream) returns (file_name) signals (not_possible(string)) end get_name
    close = proc (st: stream) signals (not_possible(string)) end close
    abort = proc (st: stream) end abort
    is_closed = proc (st: stream) returns (bool) end is_closed
    is_terminal = proc (st: stream) returns (bool) end is_terminal
    getl = proc (st: stream) returns (string) signals (end_of_file, not_possible(string)) end getl
    putl = proc (st: stream, line: string) signals (not_possible(string)) end putl
    gets = proc (st: stream, term: string) returns (string) signals (end_of_file, not_possible(string)) end gets
    gets_image = proc (st: stream, term: string) returns (string) signals (end_of_file, not_possible(string)) end gets_image
    puts = proc (st: stream, s: string) signals (not_possible(string)) end puts
    puts_image = proc (st: stream, s: string) signals (not_possible(string)) end puts_image
    putzero = proc (st: stream, s: string, size: int) signals (not_possible(string), negative_field_width) end putzero
    putleft = proc (st: stream, s: string, size: int) signals (not_possible(string), negative_field_width) end putleft
    putright = proc (st: stream, s: string, size: int) signals (not_possible(string), negative_field_width) end putright
    putspace = proc (st: stream, len: int) signals (not_possible(string), negative_field_width) end putspace
    create_input = proc (s: string) returns (stream) end create_input
    create_output = proc () returns (stream) end create_output
    get_contents = proc (st: stream) returns (string) signals (not_possible(string)) end get_contents
    getbuf = proc (st: stream, term: string) returns (string) signals (not_possible(string), end_of_file) end getbuf
    display = proc (st: stream, s: string) returns (bool) signals (not_possible(string)) end display
    modify_display = proc (st: stream, term: string) signals (not_possible(string)) end modify_display
    get_prompt = proc (st: stream) returns (string) end get_prompt
    set_prompt = proc (st: stream, prompt: string) end set_prompt
    get_rescan = proc (st: stream) returns (string) end get_rescan
    set_rescan = proc (st: stream, s: string) signals (not_possible(string)) end set_rescan
    get_input_buffered = proc (st: stream) returns (bool) end get_input_buffered
    set_input_buffered = proc (st: stream, flag: bool) end set_input_buffered
    get_output_buffered = proc (st: stream) returns (bool) end get_output_buffered
    set_output_buffered = proc (st: stream, flag: bool) end set_output_buffered
    get_eof_flag = proc (st: stream) returns (bool) end get_eof_flag
    set_eof_flag = proc (st: stream, eofok: bool) signals (not_possible(string)) end set_eof_flag
    equal = proc (x,y: stream) returns (bool) end equal
    similar = proc (x,y: stream) returns (bool) end similar
    copy = proc (x: stream) returns (stream) end copy
    _reset = proc () end _reset
    _close_all = proc () end _close_all
    _open_streams = iter () yields (stream) end _open_streams
    print = proc (x: stream, ps: pstream) end print
    end stream

e_form = proc (x: real, i, f: int) returns (string) signals (illegal_field_width) end e_form
f_form = proc (x: real, i, f: int) returns (string) signals (illegal_field_width, insufficient_field_width) end f_form
g_form = proc (x: real, i, f: int) returns (string) signals (illegal_field_width, insufficient_field_width) end g_form

% Library routines. The specifications are derived from the files lib/etc.spc
% and lib/random.spc of the Portable CLU compiler (same copyright notice).

random = cluster is reset, seed, next
    rep = null
    reset = proc () end reset
    seed = proc (x: int) end seed
    next = proc (x: int) returns (int) end next
    end random

exp = proc (x: real) returns (real) signals (overflow, underflow) end exp
log = proc (x: real) returns (real) signals (undefined) end log
sin = proc (x: real) returns (real) end sin
cos = proc (x: real) returns (real) end cos
tan = proc (x: real) returns (real) signals (overflow, underflow) end tan
sqrt = proc (x: real) returns (real) signals (complex_result) end sqrt

get_argv = proc () returns (sequence[string]) end get_argv
get_jcl = proc () returns (string) end get_jcl
file_exists = proc (fn: file_name) returns (bool) signals (not_possible(string)) end file_exists
sleep = proc (secs: int) end sleep
quit_ = proc () end quit_
connected_dir = proc () returns (string) end connected_dir
set_connected_dir = proc (s: string) signals (bad_format, not_possible(string)) end set_connected_dir
create_directory = proc (fn: file_name, mode: int) signals (not_possible(string)) end create_directory
delete_directory = proc (fn: file_name) signals (not_possible(string)) end delete_directory
file_date = proc (fn: file_name, read: bool) returns (date) signals (not_possible(string)) end file_date

gc = proc () returns (int) end gc
_get_runtime = proc () returns (int, int, int) end _get_runtime

% System routines of useful.lib and lowlev.lib (from lib/etc.spc and
% lib/_gc.spc of the Portable CLU compiler, same copyright notice). The
% routines of the garbage collector interface signal not_applicable, as
% etc.spc prescribes for implementations other than PCLU.

_environ = proc (name: string) returns (string) signals (not_found) end _environ
_environs = iter () yields (string) end _environs
_get_pid = proc () returns (int) end _get_pid
_host_name = proc () returns (string) end _host_name
_real_time = proc () returns (int) end _real_time
_sleep = proc (millis: int) end _sleep
_exit = proc (status: int) end _exit

_home_dir = proc (user: string) returns (string) signals (not_found) end _home_dir
_file_exists = proc (fs: string, ftype: int) returns (bool) signals (not_possible(string)) end _file_exists
_file_facts = proc (fn: file_name) returns (int, int) signals (not_possible(string)) end _file_facts
link_file = proc (ofn, nfn: file_name) signals (not_possible(string)) end link_file
symlink_file = proc (ofn, nfn: file_name) signals (not_possible(string)) end symlink_file
unix_cmd = proc (cmd: string) end unix_cmd
set_argv = proc (ss: sequence[string]) end set_argv
host_address = proc (host: string) returns (int, int) signals (not_found, bad_address) end host_address
_get_version = proc () returns (int) end _get_version
_local_time = proc (l, r: int) returns (date) end _local_time

_gc = cluster is count, gc
    rep = any
    count = proc () returns (int) end count
    gc = proc () end gc
    end _gc

_gc_control = proc (add, mask: int) signals (illegal) end _gc_control
_get_active_heap = proc () returns (int) signals (not_applicable) end _get_active_heap
_get_max_heap = proc () returns (int) signals (not_applicable) end _get_max_heap
_set_max_heap = proc (n: int) signals (not_applicable, illegal, illegal_size(int)) end _set_max_heap
_get_min_gc = proc () returns (int) signals (not_applicable) end _get_min_gc
_set_min_gc = proc (n: int) signals (not_applicable, toobig, negative_size) end _set_min_gc
_heap_size = proc () returns (int) end _heap_size
_cluref_size = proc () returns (int) signals (not_applicable) end _cluref_size

% Routines of useful.lib that are implemented in C in the Portable CLU compiler.
% The specifications are derived from its files lib/mint.spc and lib/table.spc
% (same copyright notice).

i_and = proc (i, j: int) returns (int) signals (overflow) end i_and
i_or = proc (i, j: int) returns (int) signals (overflow) end i_or
i_xor = proc (i, j: int) returns (int) signals (overflow) end i_xor
i_not = proc (i: int) returns (int) signals (overflow) end i_not
i_shift = proc (i, cnt: int) returns (int) signals (overflow) end i_shift
i_rotate = proc (i, cnt: int) returns (int) signals (overflow) end i_rotate
i_get = proc (i, start, cnt: int) returns (int) signals (bounds, illegal_size, overflow) end i_get
i_set = proc (i, start, cnt, val: int) returns (int) signals (bounds, illegal_size, overflow) end i_set
i_get1 = proc (i, bit: int) returns (bool) signals (bounds) end i_get1
i_set1 = proc (i, bit: int, val: bool) returns (int) signals (bounds, overflow) end i_set1
i_first1 = proc (i: int) returns (int) signals (none) end i_first1
i_last1 = proc (i: int) returns (int) signals (none) end i_last1

hash = proc (s: string, size: int) returns (int) end hash
hash_int = proc (i, size: int) returns (int) end hash_int
