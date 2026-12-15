// Copies clu-jvm.jar (built with `./mvnw package` in the repository root) into server/, and the
// license of the repository next to the manifest, before the extension is packaged.

'use strict';

const fs = require('fs');
const path = require('path');

const root = path.resolve(__dirname, '..', '..');
const extension = path.resolve(__dirname, '..');
const jar = path.join(root, 'target', 'clu-jvm.jar');

if (!fs.existsSync(jar)) {
    console.error(`copy-server: ${jar} does not exist; build it with ./mvnw package in ${root}`);
    process.exit(1);
}
fs.mkdirSync(path.join(extension, 'server'), { recursive: true });
fs.copyFileSync(jar, path.join(extension, 'server', 'clu-jvm.jar'));
fs.copyFileSync(path.join(root, 'LICENSE'), path.join(extension, 'LICENSE'));
console.log(`copy-server: copied ${jar}`);
