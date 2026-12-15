% CLU interface 1
% int-bits: 32
% interface-hash: sha256:9c75ae69d8b09ef07916157faecf98a5980344301da20610752ee9627c54059d

ordset = cluster [t: type] is create, insert, member, size, elements
            where t has equal: proctype (t, t) returns (bool), t has lt: proctype (t, t) returns (bool)
    rep = any
    create = proc () returns (cvt)
        end create
    insert = proc (s: cvt, x: t)
        end insert
    member = proc (s: cvt, x: t) returns (bool)
        end member
    size = proc (s: cvt) returns (int)
        end size
    elements = iter (s: cvt) yields (t)
        end elements
    end ordset
