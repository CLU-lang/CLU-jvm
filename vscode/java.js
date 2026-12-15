// Checks the version of the Java runtime that runs clu-jvm.jar. Plain Node, without VS Code
// APIs, so that the tests can load it.

'use strict';

const { execFile } = require('child_process');

/** The oldest Java release that can run clu-jvm.jar. */
const MIN_JAVA = 25;

/**
 * The major version in the output of `java -version`, or undefined if there is none.
 * Java 8 and older report "1.8.0_482"; later releases report "25.0.5", "26-ea" or "25".
 */
function parseJavaVersion(output) {
    const match = /version "([^"]+)"/.exec(output);
    if (!match) {
        return undefined;
    }
    const parts = match[1].split(/[.\-+_]/);
    const first = parseInt(parts[0], 10);
    const major = first === 1 && parts.length > 1 ? parseInt(parts[1], 10) : first;
    return Number.isNaN(major) ? undefined : major;
}

/**
 * Runs `java -version`. Resolves to the major version (undefined if the output names none),
 * rejects if the program cannot be run.
 */
function javaMajorVersion(java) {
    return new Promise((resolve, reject) => {
        execFile(java, ['-version'], { timeout: 15000, windowsHide: true }, (err, stdout, stderr) => {
            const output = `${stderr}\n${stdout}`;
            if (err && !/version "/.test(output)) {
                reject(err);
                return;
            }
            resolve(parseJavaVersion(output));
        });
    });
}

module.exports = { MIN_JAVA, parseJavaVersion, javaMajorVersion };
