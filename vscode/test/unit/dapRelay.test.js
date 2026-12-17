'use strict';

const assert = require('node:assert');
const test = require('node:test');
const { FrameReader, frame } = require('../../dapRelay');

function collect() {
    const messages = [];
    return { messages, reader: new FrameReader((m) => messages.push(m)) };
}

test('reads a message that comes in one piece', () => {
    const { messages, reader } = collect();
    reader.push(frame({ seq: 1, type: 'request', command: 'initialize' }));
    assert.deepStrictEqual(messages, [{ seq: 1, type: 'request', command: 'initialize' }]);
});

test('reads messages split anywhere and joined together', () => {
    const { messages, reader } = collect();
    const bytes = Buffer.concat([frame({ a: 1 }), frame({ b: 'two' }), frame({ c: [3] })]);
    for (let i = 0; i < bytes.length; i += 3) {
        reader.push(bytes.subarray(i, Math.min(bytes.length, i + 3)));
    }
    assert.deepStrictEqual(messages, [{ a: 1 }, { b: 'two' }, { c: [3] }]);
});

test('counts the length in bytes of UTF-8', () => {
    const { messages, reader } = collect();
    const bytes = frame({ text: 'naïve café ✓' });
    assert.ok(bytes.toString('ascii').startsWith(`Content-Length: ${Buffer.byteLength('{"text":"naïve café ✓"}')}`));
    reader.push(bytes.subarray(0, bytes.length - 2));
    assert.deepStrictEqual(messages, []);
    reader.push(bytes.subarray(bytes.length - 2));
    assert.deepStrictEqual(messages, [{ text: 'naïve café ✓' }]);
});

test('takes other header fields and any case', () => {
    const { messages, reader } = collect();
    reader.push(Buffer.from('Content-Type: x\r\ncontent-length: 2\r\n\r\n{}', 'ascii'));
    assert.deepStrictEqual(messages, [{}]);
});

test('refuses a header without a length', () => {
    const { reader } = collect();
    assert.throws(() => reader.push(Buffer.from('X: 1\r\n\r\n{}', 'ascii')));
});
