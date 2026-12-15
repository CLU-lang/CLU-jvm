'use strict';

const assert = require('node:assert');
const path = require('node:path');
const test = require('node:test');
const { MIN_JAVA, parseJavaVersion, javaMajorVersion } = require('../../java');

test('parses the versions of old and new Java releases', () => {
    assert.strictEqual(parseJavaVersion('java version "1.8.0_482"\nJava(TM) SE Runtime Environment'), 8);
    assert.strictEqual(parseJavaVersion('openjdk version "25.0.5" 2025-10-21 LTS'), 25);
    assert.strictEqual(parseJavaVersion('openjdk version "26-ea" 2026-03-17'), 26);
    assert.strictEqual(parseJavaVersion('openjdk version "25" 2025-09-16'), 25);
    assert.strictEqual(parseJavaVersion('openjdk version "11.0.2" 2019-01-15'), 11);
    assert.strictEqual(parseJavaVersion('Picked up JAVA_TOOL_OPTIONS: -Xmx1g\nopenjdk version "25.0.1"'), 25);
});

test('has no version for output without one', () => {
    assert.strictEqual(parseJavaVersion(''), undefined);
    assert.strictEqual(parseJavaVersion('Error: could not create the Java Virtual Machine.'), undefined);
    assert.strictEqual(parseJavaVersion('openjdk version "x.y"'), undefined);
});

test('rejects a program that does not exist', async () => {
    await assert.rejects(javaMajorVersion(path.join(__dirname, 'no-such-java')));
});

test('reads the version of a real Java runtime', { skip: !process.env.CLU_TEST_JAVA }, async () => {
    const major = await javaMajorVersion(process.env.CLU_TEST_JAVA);
    assert.ok(major >= MIN_JAVA, `version ${major}`);
});
