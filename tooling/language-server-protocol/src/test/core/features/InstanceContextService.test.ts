import {describe, it} from 'mocha';
import assert from 'assert';
import {ErrorCodes, ResponseError} from 'vscode-languageserver';
import {KsonTooling, ToolingDocument} from 'kson-tooling';
import {instanceContext} from '../../../core/features/InstanceContextService.js';
import {KsonDocument} from '../../../core/document/KsonDocument.js';
import {createKsonDocument, createKsonSchemaDocument, SCHEMA_URI, TEST_URI} from '../../TestHelpers.js';

describe('InstanceContextService', () => {
    const document = createKsonDocument('port: 80\n', 'type: object\nproperties:\n  port:\n    type: integer\n');
    const openDocuments = (uri: string): KsonDocument | undefined => uri === TEST_URI ? document : undefined;

    function report(of: KsonDocument, schema: ToolingDocument, instancePointer: string, maxBytes = 8000): string {
        return KsonTooling.getInstance().getInstanceContext(of.getToolingDocument(), schema, instancePointer, maxBytes);
    }

    /** The message of the invalid-params error {@link instanceContext} throws for `params` */
    function rejection(params: unknown, lookup = openDocuments): string {
        try {
            instanceContext(params, lookup);
        } catch (error) {
            assert.ok(error instanceof ResponseError, String(error));
            assert.strictEqual(error.code, ErrorCodes.InvalidParams);
            return error.message;
        }
        assert.fail(`accepted ${JSON.stringify(params)}`);
    }

    it('should report on an instance pointer against the schema of the document', () => {
        const response = instanceContext({textDocument: {uri: TEST_URI}, instancePointer: '/port'}, openDocuments);

        assert.deepStrictEqual(response, {
            schemaUri: SCHEMA_URI,
            instancePointer: '/port',
            documentVersion: 1,
            content: report(document, document.getSchemaToolingDocument(), '/port')
        });
        assert.ok(response.content.startsWith('# Instance context\n'), response.content);
    });

    it('should report on the innermost value at a position', () => {
        const atValue = instanceContext({textDocument: {uri: TEST_URI}, position: {line: 0, character: 7}}, openDocuments);
        const atKey = instanceContext({textDocument: {uri: TEST_URI}, position: {line: 0, character: 1}}, openDocuments);

        assert.strictEqual(atValue.instancePointer, '/port');
        assert.strictEqual(atValue.content, report(document, document.getSchemaToolingDocument(), '/port'));
        assert.strictEqual(atKey.instancePointer, '');
    });

    it('should pass maxBytes on to the report', () => {
        const response = instanceContext({textDocument: {uri: TEST_URI}, instancePointer: '', maxBytes: 300}, openDocuments);

        assert.strictEqual(response.content, report(document, document.getSchemaToolingDocument(), '', 300));
    });

    it('should report on a schema document against its metaschema', () => {
        const schemaDocument = createKsonSchemaDocument('type: object\n', 'properties:\n  type:\n    enum: [object, string]\n');

        const response = instanceContext(
            {textDocument: {uri: SCHEMA_URI}, instancePointer: '/type'},
            uri => uri === SCHEMA_URI ? schemaDocument : undefined
        );

        assert.strictEqual(response.schemaUri, schemaDocument.getMetaSchemaDocument().uri);
        assert.strictEqual(response.content, report(schemaDocument, schemaDocument.getMetaSchemaToolingDocument(), '/type'));
    });

    it('should reject parameters that are missing, unknown or of the wrong type', () => {
        const textDocument = {uri: TEST_URI};
        const pointerOrPosition = 'Pass exactly one of instancePointer and position';
        const badPointer = 'instancePointer must be a JSON Pointer of at most 4096 characters';
        const badPosition = 'position must be {line, character} with zero-based integers';
        const badMaxBytes = 'maxBytes must be an integer from 256 to 16000';
        const cases: [unknown, string][] = [
            [null, 'Expected instance context parameters'],
            [[textDocument], 'Expected instance context parameters'],
            [{textDocument, instancePointer: '', extra: 1}, 'Unknown instance context parameter: extra'],
            [{instancePointer: ''}, 'textDocument.uri is required'],
            [{textDocument: {uri: TEST_URI, version: 1}, instancePointer: ''}, 'Unknown textDocument parameter: version'],
            [{textDocument}, pointerOrPosition],
            [{textDocument, instancePointer: '', position: {line: 0, character: 0}}, pointerOrPosition],
            [{textDocument, instancePointer: 7}, badPointer],
            [{textDocument, instancePointer: '/' + 'a'.repeat(4096)}, badPointer],
            [{textDocument, position: {line: -1, character: 0}}, badPosition],
            [{textDocument, position: {line: 0.5, character: 0}}, badPosition],
            [{textDocument, position: {line: 0}}, badPosition],
            [{textDocument, instancePointer: '', maxBytes: 255}, badMaxBytes],
            [{textDocument, instancePointer: '', maxBytes: 16001}, badMaxBytes],
            [{textDocument, instancePointer: '', maxBytes: '8000'}, badMaxBytes],
        ];
        for (const [params, message] of cases) {
            assert.strictEqual(rejection(params), message, JSON.stringify(params));
        }
    });

    it('should reject a document that is not open or has no schema', () => {
        const withoutSchema = createKsonDocument('port: 80\n');

        assert.strictEqual(rejection({textDocument: {uri: 'file:///closed.kson'}, instancePointer: ''}), 'The document must be open');
        assert.strictEqual(
            rejection({textDocument: {uri: TEST_URI}, instancePointer: ''}, () => withoutSchema),
            'No schema is configured for this document'
        );
    });

    it('should reject a pointer the report cannot read with the report error', () => {
        const error = report(document, document.getSchemaToolingDocument(), 'port');

        assert.ok(error.startsWith('Instance context error:'), error);
        assert.strictEqual(rejection({textDocument: {uri: TEST_URI}, instancePointer: 'port'}), error);
    });
});
