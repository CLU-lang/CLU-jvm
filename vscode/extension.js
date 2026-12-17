// CLU for VS Code: starts the CLU language server and runs CLU files.
//
// The language server is clu-jvm.jar run as `java -jar clu-jvm.jar --lsp`; it speaks the
// Language Server Protocol over stdin and stdout. It gets the settings of each workspace
// folder (the width of int and the library units) when it starts, and it is restarted when a
// setting changes. Locations in the bundled CLU library have the URI scheme clu-library; their
// text comes from the server.
//
// The command CLU: Run File runs `java -jar clu-jvm.jar [--int-bits=64] [--lib X]... file.clu`
// in a task terminal, so a program can also read its input there.
//
// The debugger is clu-jvm.jar too. With the launch attribute console "debugConsole" (the default)
// VS Code runs `java -jar clu-jvm.jar --dap` and speaks the Debug Adapter Protocol over its stdin
// and stdout; the program's output goes to the Debug Console. With "integratedTerminal" the
// program runs in a terminal, where it can also read input: the extension listens on a port of
// this computer, the terminal runs `java -jar clu-jvm.jar --dap-connect=PORT:TOKEN`, which
// connects to it and sends the token first, and the extension relays the messages.
//
// Before any of them starts, the extension runs `java -version` and refuses a Java runtime older
// than MIN_JAVA with a message that points to the setting clu.java.

'use strict';

const crypto = require('crypto');
const fs = require('fs');
const net = require('net');
const path = require('path');
const vscode = require('vscode');
const { LanguageClient } = require('vscode-languageclient/node');
const { MIN_JAVA, javaMajorVersion } = require('./java');
const { FrameReader, frame } = require('./dapRelay');

const LIBRARY_SCHEME = 'clu-library';

let client;
let starting;

/** The results of `java -version` by executable, cleared when the settings change. */
const javaChecks = new Map();

/** The Java executable: the setting clu.java, else JAVA_HOME/bin/java, else java on the PATH. */
function javaExecutable() {
    const configured = vscode.workspace.getConfiguration('clu').get('java');
    if (configured) {
        return configured;
    }
    const home = process.env.JAVA_HOME;
    if (home) {
        const exe = path.join(home, 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
        if (fs.existsSync(exe)) {
            return exe;
        }
    }
    return 'java';
}

/** Shows an error about the Java runtime, with a button that opens the setting clu.java. */
function showJavaError(message) {
    const open = 'Open Settings';
    vscode.window.showErrorMessage(
        `${message} Set "clu.java" to the java executable of a JDK ${MIN_JAVA} or later.`, open)
        .then((choice) => {
            if (choice === open) {
                vscode.commands.executeCommand('workbench.action.openSettings', 'clu.java');
            }
        });
}

/**
 * Whether java can run clu-jvm.jar. If not, shows why and returns false. A runtime whose
 * output names no version is given the benefit of the doubt.
 */
async function checkJava(java) {
    let check = javaChecks.get(java);
    if (!check) {
        check = javaMajorVersion(java).then((major) => ({ major }), (err) => ({ err }));
        javaChecks.set(java, check);
    }
    const { major, err } = await check;
    if (err) {
        javaChecks.delete(java);
        const reason = err.code === 'ENOENT' ? 'there is no such program' : (err.message || String(err));
        showJavaError(`CLU: could not run '${java}': ${reason}.`);
        return false;
    }
    if (major !== undefined && major < MIN_JAVA) {
        showJavaError(`CLU: '${java}' is Java ${major}, but CLU needs Java ${MIN_JAVA} or later.`);
        return false;
    }
    return true;
}

/** The path of clu-jvm.jar: the setting clu.server.jar, else the jar that comes with the extension. */
function cluJar(context) {
    const configured = vscode.workspace.getConfiguration('clu').get('server.jar');
    return configured || path.join(context.extensionPath, 'server', 'clu-jvm.jar');
}

/** The library units of a folder's settings, as absolute paths. */
function libraries(config, base) {
    return (config.get('libraries') || []).map((library) => path.resolve(base, library));
}

/** The options of clu for a file: the int width and the library units, from the settings of its folder. */
function cluOptions(uri) {
    const config = vscode.workspace.getConfiguration('clu', uri);
    const options = [];
    if (config.get('intBits') === 64) {
        options.push('--int-bits=64');
    }
    const folder = vscode.workspace.getWorkspaceFolder(uri);
    const base = folder ? folder.uri.fsPath : path.dirname(uri.fsPath);
    for (const library of libraries(config, base)) {
        options.push('--lib', library);
    }
    return options;
}

/** The settings the server gets when it starts: those of every workspace folder. */
function initializationOptions() {
    const folders = (vscode.workspace.workspaceFolders || []).map((folder) => {
        const config = vscode.workspace.getConfiguration('clu', folder.uri);
        return {
            uri: folder.uri.toString(),
            intBits: config.get('intBits') === 64 ? 64 : 32,
            libraries: libraries(config, folder.uri.fsPath),
        };
    });
    const intBits = vscode.workspace.getConfiguration('clu').get('intBits') === 64 ? 64 : 32;
    return { intBits, folders };
}

async function startClient(context) {
    const jar = cluJar(context);
    if (!fs.existsSync(jar)) {
        vscode.window.showErrorMessage(`CLU: there is no clu-jvm.jar at '${jar}'. ` +
            'Set "clu.server.jar" to the path of clu-jvm.jar.');
        return;
    }
    const java = javaExecutable();
    if (!(await checkJava(java))) {
        return;
    }
    const serverOptions = { command: java, args: ['-jar', jar, '--lsp'] };
    const clientOptions = {
        documentSelector: [
            { scheme: 'file', language: 'clu' },
            { scheme: 'untitled', language: 'clu' },
            { scheme: LIBRARY_SCHEME, language: 'clu' },
        ],
        initializationOptions: initializationOptions(),
        synchronize: {
            fileEvents: vscode.workspace.createFileSystemWatcher('**/*.{clu,spc,equ}'),
        },
    };
    const c = new LanguageClient('clu', 'CLU Language Server', serverOptions, clientOptions);
    try {
        await c.start();
        client = c;
    } catch (err) {
        showJavaError(`CLU: could not start the language server with '${java}' (${err.message || err}).`);
    }
}

async function stopClient() {
    const c = client;
    client = undefined;
    if (c) {
        try {
            await c.stop();
        } catch (err) {
            // the server is gone already
        }
    }
}

/** Restarts the server, one restart at a time. */
function restart(context) {
    starting = (starting || Promise.resolve()).then(async () => {
        await stopClient();
        javaChecks.clear();
        await startClient(context);
    });
    return starting;
}

async function runFile(context, uri) {
    let document;
    if (uri instanceof vscode.Uri) {
        document = await vscode.workspace.openTextDocument(uri);
    } else if (vscode.window.activeTextEditor) {
        document = vscode.window.activeTextEditor.document;
    }
    if (!document || document.languageId !== 'clu') {
        vscode.window.showErrorMessage('CLU: open a CLU file to run it.');
        return;
    }
    if (document.uri.scheme !== 'file') {
        vscode.window.showErrorMessage('CLU: only a file on disk can be run.');
        return;
    }
    if (document.isDirty && !(await document.save())) {
        return;
    }
    const jar = cluJar(context);
    if (!fs.existsSync(jar)) {
        vscode.window.showErrorMessage(`CLU: there is no clu-jvm.jar at '${jar}'. ` +
            'Set "clu.server.jar" to the path of clu-jvm.jar.');
        return;
    }
    const java = javaExecutable();
    if (!(await checkJava(java))) {
        return;
    }
    const file = document.uri.fsPath;
    const args = ['-jar', jar, ...cluOptions(document.uri), file];
    const scope = vscode.workspace.getWorkspaceFolder(document.uri) || vscode.TaskScope.Workspace;
    const task = new vscode.Task({ type: 'clu', file }, scope, path.basename(file), 'clu',
        new vscode.ProcessExecution(java, args, { cwd: path.dirname(file) }));
    task.presentationOptions = {
        reveal: vscode.TaskRevealKind.Always,
        focus: true,
        panel: vscode.TaskPanelKind.Dedicated,
        clear: true,
    };
    try {
        await vscode.tasks.executeTask(task);
    } catch (err) {
        showJavaError(`CLU: could not run '${java}' (${err.message || err}).`);
    }
}

// ---------------------------------------------------------------- the debugger

/** Debugs a CLU file: the one given, or the file in the active editor. */
async function debugFile(uri) {
    let document;
    if (uri instanceof vscode.Uri) {
        document = await vscode.workspace.openTextDocument(uri);
    } else if (vscode.window.activeTextEditor) {
        document = vscode.window.activeTextEditor.document;
    }
    if (!document || document.languageId !== 'clu' || document.uri.scheme !== 'file') {
        vscode.window.showErrorMessage('CLU: open a CLU file on disk to debug it.');
        return;
    }
    if (document.isDirty && !(await document.save())) {
        return;
    }
    const folder = vscode.workspace.getWorkspaceFolder(document.uri);
    await vscode.debug.startDebugging(folder, {
        type: 'clu',
        name: `Debug ${path.basename(document.uri.fsPath)}`,
        request: 'launch',
        program: document.uri.fsPath,
    });
}

/** Completes launch configurations; without a launch.json, F5 debugs the active CLU file. */
const debugConfigurations = {
    resolveDebugConfiguration(folder, config) {
        if (!config.type && !config.request && !config.name) {
            const editor = vscode.window.activeTextEditor;
            if (editor && editor.document.languageId === 'clu') {
                config.type = 'clu';
                config.name = 'Debug CLU file';
                config.request = 'launch';
                config.program = '${file}';
            }
        }
        if (!config.program) {
            vscode.window.showErrorMessage('CLU: the launch configuration names no program to debug.');
            return undefined;
        }
        return config;
    },

    async resolveDebugConfigurationWithSubstitutedVariables(folder, config) {
        const program = path.resolve(folder ? folder.uri.fsPath : '', config.program);
        if (!fs.existsSync(program)) {
            vscode.window.showErrorMessage(`CLU: there is no program '${program}' to debug.`);
            return undefined;
        }
        const document = vscode.workspace.textDocuments.find((d) => d.uri.scheme === 'file'
            && path.resolve(d.uri.fsPath) === program);
        if (document && document.isDirty && !(await document.save())) {
            return undefined;
        }
        config.program = program;
        config.cwd = config.cwd ? path.resolve(folder ? folder.uri.fsPath : path.dirname(program), config.cwd)
            : path.dirname(program);
        if (!config.cluOptions) {
            config.cluOptions = cluOptions(vscode.Uri.file(program));
        }
        if (!(await checkJava(javaExecutable()))) {
            return undefined;
        }
        return config;
    },
};

/** Starts the debugger for a session: over stdio, or in a terminal through a relay. */
function debugAdapters(context) {
    return {
        async createDebugAdapterDescriptor(session) {
            const jar = cluJar(context);
            if (!fs.existsSync(jar)) {
                throw new Error(`there is no clu-jvm.jar at '${jar}'; set "clu.server.jar"`);
            }
            const java = javaExecutable();
            const config = session.configuration;
            if (config.console === 'integratedTerminal') {
                return terminalAdapter(java, jar, config);
            }
            return new vscode.DebugAdapterExecutable(java, ['-jar', jar, '--dap'], { cwd: config.cwd });
        },
    };
}

/** The terminal of the last debug session that ran in one, so that the next one replaces it. */
let debugTerminal;

/** How long the debugger in the terminal may take to connect. */
const CONNECT_MILLIS = 30000;

async function terminalAdapter(java, jar, config) {
    const token = crypto.randomBytes(16).toString('hex');
    const server = net.createServer();
    await new Promise((resolve, reject) => {
        server.once('error', reject);
        server.listen(0, '127.0.0.1', resolve);
    });
    const adapter = new RelayAdapter(server, token);
    if (debugTerminal) {
        debugTerminal.dispose();
    }
    debugTerminal = vscode.window.createTerminal({
        name: `CLU: ${path.basename(config.program)}`,
        shellPath: java,
        shellArgs: ['-jar', jar, `--dap-connect=${server.address().port}:${token}`],
        cwd: config.cwd,
    });
    debugTerminal.show();
    return new vscode.DebugAdapterInlineImplementation(adapter);
}

/**
 * Relays messages between VS Code and the debugger in a terminal. The first connection that
 * sends the token is the debugger; any other is closed. Messages from VS Code wait until it is
 * connected.
 */
class RelayAdapter {
    constructor(server, token) {
        this.emitter = new vscode.EventEmitter();
        this.onDidSendMessage = this.emitter.event;
        this.server = server;
        this.socket = undefined;
        this.waiting = [];
        this.ended = false;
        this.reader = new FrameReader((message) => this.emitter.fire(message));
        this.timer = setTimeout(() => {
            if (!this.socket) {
                this.end('CLU: the debugger in the terminal did not connect.\n');
            }
        }, CONNECT_MILLIS);
        server.on('connection', (socket) => this.accept(socket, token));
    }

    accept(socket, token) {
        if (this.socket || this.ended) {
            socket.destroy();
            return;
        }
        let head = Buffer.alloc(0);
        let known = false;
        socket.on('data', (data) => {
            if (!known) {
                head = Buffer.concat([head, data]);
                const end = head.indexOf(10);
                if (end < 0) {
                    if (head.length > 256) {
                        socket.destroy();
                    }
                    return;
                }
                if (head.subarray(0, end).toString('ascii').trim() !== token || this.socket) {
                    socket.destroy();
                    return;
                }
                known = true;
                this.socket = socket;
                clearTimeout(this.timer);
                this.server.close();
                for (const message of this.waiting) {
                    socket.write(frame(message));
                }
                this.waiting = [];
                data = head.subarray(end + 1);
            }
            try {
                this.reader.push(data);
            } catch (err) {
                this.end(`CLU: a bad message from the debugger: ${err.message}\n`);
            }
        });
        socket.on('error', () => {});
        socket.on('close', () => {
            if (this.socket === socket) {
                this.end();
            }
        });
    }

    /** Ends the session, with a message for the Debug Console. */
    end(text) {
        if (this.ended) {
            return;
        }
        this.ended = true;
        if (text) {
            this.emitter.fire({ seq: 0, type: 'event', event: 'output', body: { category: 'stderr', output: text } });
        }
        this.emitter.fire({ seq: 0, type: 'event', event: 'terminated' });
        this.dispose();
    }

    handleMessage(message) {
        if (this.socket) {
            this.socket.write(frame(message));
        } else if (!this.ended) {
            this.waiting.push(message);
        }
    }

    dispose() {
        clearTimeout(this.timer);
        this.server.close();
        if (this.socket) {
            this.socket.end();
        }
    }
}

/** The text of a module of the bundled library, from the server. */
const libraryDocuments = {
    async provideTextDocumentContent(uri) {
        if (starting) {
            await starting;
        }
        if (!client) {
            return '% The CLU language server is not running.\n';
        }
        return client.sendRequest('clu/libraryText', { uri: uri.toString() });
    },
};

function activate(context) {
    context.subscriptions.push(
        vscode.commands.registerCommand('clu.runFile', (uri) => runFile(context, uri)),
        vscode.commands.registerCommand('clu.debugFile', (uri) => debugFile(uri)),
        vscode.debug.registerDebugConfigurationProvider('clu', debugConfigurations),
        vscode.debug.registerDebugAdapterDescriptorFactory('clu', debugAdapters(context)),
        vscode.commands.registerCommand('clu.restartServer', () => restart(context)),
        vscode.workspace.registerTextDocumentContentProvider(LIBRARY_SCHEME, libraryDocuments),
        vscode.workspace.onDidOpenTextDocument((document) => {
            if (document.uri.scheme === LIBRARY_SCHEME && document.languageId !== 'clu') {
                vscode.languages.setTextDocumentLanguage(document, 'clu');
            }
        }),
        vscode.workspace.onDidChangeConfiguration((event) => {
            if (event.affectsConfiguration('clu')) {
                restart(context);
            }
        }),
        vscode.workspace.onDidChangeWorkspaceFolders(() => restart(context)),
        { dispose: () => stopClient() });
    restart(context);
}

function deactivate() {
    return stopClient();
}

module.exports = { activate, deactivate };
