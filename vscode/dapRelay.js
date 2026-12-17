// The framing of the Debug Adapter Protocol, for the relay between VS Code and a debugger that
// runs in a terminal: every message is a header with Content-Length, an empty line, and a body
// of that many bytes of UTF-8 JSON.

'use strict';

/** Collects bytes and calls onMessage with every whole message, parsed. */
class FrameReader {
    constructor(onMessage) {
        this.onMessage = onMessage;
        this.buffer = Buffer.alloc(0);
    }

    /** Adds bytes; throws on a header without Content-Length or a body that is not JSON. */
    push(data) {
        this.buffer = this.buffer.length === 0 ? Buffer.from(data) : Buffer.concat([this.buffer, data]);
        for (;;) {
            const end = this.buffer.indexOf('\r\n\r\n');
            if (end < 0) {
                return;
            }
            const header = this.buffer.subarray(0, end).toString('ascii');
            const match = /(?:^|\r\n)Content-Length:\s*(\d+)/i.exec(header);
            if (!match) {
                throw new Error(`a header without Content-Length: ${header}`);
            }
            const start = end + 4;
            const length = Number(match[1]);
            if (this.buffer.length < start + length) {
                return;
            }
            const body = this.buffer.subarray(start, start + length).toString('utf8');
            this.buffer = this.buffer.subarray(start + length);
            this.onMessage(JSON.parse(body));
        }
    }
}

/** A message as the bytes of one frame. */
function frame(message) {
    const body = Buffer.from(JSON.stringify(message), 'utf8');
    return Buffer.concat([Buffer.from(`Content-Length: ${body.length}\r\n\r\n`, 'ascii'), body]);
}

module.exports = { FrameReader, frame };
