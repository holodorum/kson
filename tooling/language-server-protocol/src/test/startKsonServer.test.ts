import {describe, it} from 'mocha';
import assert from 'assert';
import {
    Disposable,
    InitializeError,
    InitializeParams,
    InitializeResult,
    ServerRequestHandler,
} from 'vscode-languageserver';
import {TextDocument} from 'vscode-languageserver-textdocument';
import {INSTANCE_CONTEXT_METHOD, InstanceContext} from '../core/features/InstanceContextService.js';
import {SCHEMA_URI, SchemaProviderTestStub, TEST_URI} from './TestHelpers.js';
import {ConnectionStub, NOOP_DISPOSABLE} from './ConnectionStub.js';
import {startKsonServer} from '../startKsonServer.js';
import {createCommandExecutor} from '../core/commands/createCommandExecutor.node.js';

/**
 * A {@link ConnectionStub} that also accepts the lifecycle and workspace registrations
 * {@link startKsonServer} makes, capturing its initialize and request handlers so tests can run the
 * handshake and send requests.
 */
class ServerConnectionStub extends ConnectionStub {
    public initializeHandler: ServerRequestHandler<InitializeParams, InitializeResult, never, InitializeError>;
    public readonly requestHandlers = new Map<string, (params: unknown) => unknown>();

    override onInitialize(handler: ServerRequestHandler<InitializeParams, InitializeResult, never, InitializeError>): Disposable {
        this.initializeHandler = handler;
        return NOOP_DISPOSABLE;
    }

    override onRequest(method: unknown, handler?: unknown): Disposable {
        this.requestHandlers.set(String(method), handler as (params: unknown) => unknown);
        return NOOP_DISPOSABLE;
    }

    // Registered by startKsonServer, but not exercised by these tests
    override onInitialized(): Disposable {
        return NOOP_DISPOSABLE;
    }

    override onDidChangeWatchedFiles(): Disposable {
        return NOOP_DISPOSABLE;
    }

    override onDidChangeConfiguration(): Disposable {
        return NOOP_DISPOSABLE;
    }

    override listen(): void {
    }

    async requestInitialize(): Promise<InitializeResult> {
        return await this.initializeHandler(
            {processId: null, rootUri: null, capabilities: {}},
            {} as any, {} as any, undefined
        ) as InitializeResult;
    }
}

describe('startKsonServer', () => {
    it('should serve instance context reports on open documents', async () => {
        const schemaProvider = new SchemaProviderTestStub();
        schemaProvider.addSchema(TEST_URI, TextDocument.create(SCHEMA_URI, 'kson', 1, 'properties:\n  port:\n    type: integer\n'));
        const connection = new ServerConnectionStub();
        startKsonServer(connection, async () => schemaProvider, createCommandExecutor);

        const {capabilities} = await connection.requestInitialize();
        connection.didOpenHandler({textDocument: {uri: TEST_URI, languageId: 'kson', version: 4, text: 'port: 80\n'}});
        const response = connection.requestHandlers.get(INSTANCE_CONTEXT_METHOD)(
            {textDocument: {uri: TEST_URI}, instancePointer: '/port'}
        ) as InstanceContext;

        assert.deepStrictEqual(capabilities.experimental, {instanceContextProvider: {method: INSTANCE_CONTEXT_METHOD, version: 1}});
        assert.strictEqual(response.schemaUri, SCHEMA_URI);
        assert.strictEqual(response.instancePointer, '/port');
        assert.strictEqual(response.documentVersion, 4);
        assert.ok(response.content.startsWith('# Instance context\n'), response.content);
    });

    it('should declare quotes, newline and space as completion trigger characters', async () => {
        const connection = new ServerConnectionStub();
        startKsonServer(connection, async () => undefined, createCommandExecutor);

        const {capabilities} = await connection.requestInitialize();

        assert.deepStrictEqual(capabilities.completionProvider?.triggerCharacters, ['"', "'", '\n', ' ']);
    });
});
