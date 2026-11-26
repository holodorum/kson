import {
    Diagnostic,
    DiagnosticSeverity
} from 'vscode-languageserver';
import {describe, it} from 'mocha';
import assert from "assert";
import {DiagnosticService} from "../../../core/features/DiagnosticService";
import {RelatedFullDocumentDiagnosticReport} from "vscode-languageserver";
import {createKsonDocument, SCHEMA_URI, TEST_URI} from '../../TestHelpers.js';


describe('KSON Diagnostics', () => {
    const TEST_DISTRIBUTION_ID = 'test-ns';
    const diagnosticService = new DiagnosticService(TEST_DISTRIBUTION_ID, true);

    function getDiagnostics(content: string, schemaContent?: string): Diagnostic[] {
        const ksonDocument = createKsonDocument(content, schemaContent);
        const report = diagnosticService.createDocumentDiagnosticReport(ksonDocument);
        return (report as RelatedFullDocumentDiagnosticReport).items;
    }

    function assertDiagnosticCount(content: string, expectedCount: number, schemaContent?: string): Diagnostic[] {
        const diagnostics = getDiagnostics(content, schemaContent);
        assert.strictEqual(diagnostics.length, expectedCount,
            `Expected ${expectedCount} diagnostics, got ${diagnostics.length}: ${diagnostics.map(d => d.message).join('; ')}`);
        return diagnostics;
    }

    describe('parse errors (no schema)', () => {
        it('should report error for empty document', () => {
            const diagnostics = assertDiagnosticCount('', 1);
            assert.strictEqual(diagnostics[0].severity, DiagnosticSeverity.Error);
            assert.strictEqual(diagnostics[0].source, TEST_DISTRIBUTION_ID);
        });

        it('should report no diagnostics for valid document', () => {
            assertDiagnosticCount('key: "value"', 0);
        });

        it('should report no diagnostics for valid object', () => {
            assertDiagnosticCount('{ "name": "test", "age": 30 }', 0);
        });

        it('should report no diagnostics for valid array', () => {
            assertDiagnosticCount('[1, 2, 3]', 0);
        });

        it('should report error for extra tokens after value', () => {
            const diagnostics = assertDiagnosticCount('key: "value" extraValue', 1);
            assert.strictEqual(diagnostics[0].severity, DiagnosticSeverity.Error);
        });

        it('should report error for unclosed curly brace', () => {
            const diagnostics = getDiagnostics('{ "name": "test"');
            assert.ok(diagnostics.length > 0, 'Should have at least one diagnostic for unclosed brace');
            assert.ok(diagnostics.some(d => d.severity === DiagnosticSeverity.Error));
        });

        it('should report both errors and warnings', () => {
            const content = [
                '- {list_item: false false}',
                '- [deceptive_indent',
                '     another_item]'
            ].join('\n');
            const diagnostics = getDiagnostics(content);
            assert.strictEqual(diagnostics.length, 2);
            assert.strictEqual(diagnostics[0].severity, DiagnosticSeverity.Error);
            assert.strictEqual(diagnostics[1].severity, DiagnosticSeverity.Warning);
        });

        it('should report a deceptive indent in plain syntax as an error', () => {
            const content = [
                '- list_item',
                '    - deceptive_indent_list_item'
            ].join('\n');
            const diagnostics = assertDiagnosticCount(content, 1);
            assert.strictEqual(diagnostics[0].severity, DiagnosticSeverity.Error);
        });

        it('should set source to the configured distribution id on all diagnostics', () => {
            const diagnostics = getDiagnostics('');
            for (const d of diagnostics) {
                assert.strictEqual(d.source, TEST_DISTRIBUTION_ID);
            }
        });

        it('should include range information on diagnostics', () => {
            const diagnostics = getDiagnostics('');
            assert.ok(diagnostics.length > 0);
            const range = diagnostics[0].range;
            assert.ok(range.start !== undefined, 'Range should have start');
            assert.ok(range.end !== undefined, 'Range should have end');
            assert.ok(typeof range.start.line === 'number');
            assert.ok(typeof range.start.character === 'number');
        });
    });

    describe('schema validation', () => {
        it('should report schema validation error for type mismatch', () => {
            const schema = `{
                type: object
                properties: {
                    age: { type: number }
                }
            }`;
            const diagnostics = getDiagnostics('{ age: "not a number" }', schema);
            assert.ok(diagnostics.length > 0, 'Should report type mismatch');
        });

        it('should report schema validation error for missing required property', () => {
            const schema = `{
                type: object
                properties: {
                    name: { type: string }
                }
                required: ["name"]
            }`;
            const diagnostics = getDiagnostics('{ age: 30 }', schema);
            assert.ok(diagnostics.length > 0, 'Should report missing required property');
        });

        it('should send no related information with a diagnostic nothing explains', () => {
            const schema = `{
                type: object
                properties: {
                    age: { type: number }
                }
            }`;
            const diagnostics = assertDiagnosticCount('{ age: "not a number" }', 1, schema);
            assert.strictEqual(diagnostics[0].relatedInformation, undefined);
        });

        it('should report schema errors above a syntax error', () => {
            const schema = `{
                type: object
                properties: {
                    age: { type: number }
                }
            }`;
            const diagnostics = assertDiagnosticCount('age: "not a number"\nnext: [1,', 2, schema);
            assert.deepStrictEqual(diagnostics.map(d => d.range.start), [
                {line: 1, character: 6},
                {line: 0, character: 6}
            ], 'the unclosed list, then the type mismatch above it');
        });

        it('should report no schema errors for valid document matching schema', () => {
            const schema = `{
                type: object
                properties: {
                    name: { type: string }
                    age: { type: number }
                }
            }`;
            assertDiagnosticCount('{ name: "Alice", age: 30 }', 0, schema);
        });
    });

    it('should return empty report for null document', () => {
        const report = diagnosticService.createDocumentDiagnosticReport(null);
        const items = (report as RelatedFullDocumentDiagnosticReport).items;
        assert.strictEqual(items.length, 0);
    });

    describe('schema parse failure', () => {
        it('should handle invalid schema gracefully and still return parse errors', () => {
            // Invalid schema content that can't be parsed as a valid JSON Schema
            const invalidSchema = '{ this is not valid : : : }}}';
            // Document with a parse error
            const diagnostics = getDiagnostics('key: "value" extra', invalidSchema);
            // Should still return at least the document parse errors, not crash
            assert.ok(diagnostics.length > 0, 'Should return document parse errors even when schema is invalid');
            for (const d of diagnostics) {
                assert.strictEqual(d.source, TEST_DISTRIBUTION_ID);
            }
        });

        it('should report the unusable schema for a valid document', () => {
            const invalidSchema = '{ broken schema {{{{';
            const diagnostics = getDiagnostics('key: "value"', invalidSchema);
            // The document is valid, but it was never validated against the schema: saying nothing
            // here would report the document as fully checked
            assert.strictEqual(diagnostics.length, 1);
            assert.strictEqual(diagnostics[0].severity, DiagnosticSeverity.Error);
            assert.deepStrictEqual(diagnostics[0].range, {
                start: {line: 0, character: 0},
                end: {line: 0, character: 0}
            });
        });
    });

    it('should return only parse errors when no schema is configured', () => {
        const diagnostics = getDiagnostics('key: "value" extra');
        assert.ok(diagnostics.length > 0);
        // All diagnostics should come from parse errors only
        for (const d of diagnostics) {
            assert.strictEqual(d.source, TEST_DISTRIBUTION_ID);
        }
    });

    describe('schema cache correctness', () => {
        it('should produce identical diagnostics on repeated calls with same schema', () => {
            const schema = `{
                type: object
                properties: {
                    age: { type: number }
                }
            }`;
            const first = getDiagnostics('{ age: "not a number" }', schema);
            const second = getDiagnostics('{ age: "not a number" }', schema);

            assert.ok(first.length > 0, 'Should have schema validation errors');
            assert.deepStrictEqual(first, second, 'Repeated calls should produce identical results');
        });

        it('should produce correct diagnostics when schema changes between calls', () => {
            const numberSchema = `{
                type: object
                properties: {
                    age: { type: number }
                }
            }`;
            const stringSchema = `{
                type: object
                properties: {
                    age: { type: string }
                }
            }`;

            const withNumberSchema = getDiagnostics('{ age: "hello" }', numberSchema);
            assert.ok(withNumberSchema.length > 0, 'String value should fail number schema');

            const withStringSchema = getDiagnostics('{ age: "hello" }', stringSchema);
            assert.strictEqual(withStringSchema.length, 0, 'String value should pass string schema');
        });
    });

    describe('a failed union', () => {
        // a shape is a circle, square or triangle: each branch pins `kind`, is closed, and has a title
        const shapes = `{
            "type": "object",
            "properties": {
                "shape": {
                    "oneOf": [{ "$ref": "#/$defs/circle" }, { "$ref": "#/$defs/square" }, { "$ref": "#/$defs/tri" }]
                }
            },
            "$defs": {
                "circle": {
                    "title": "Circle", "type": "object", "additionalProperties": false, "required": ["kind", "radius"],
                    "properties": { "kind": { "const": "circle" }, "radius": { "type": "number" } }
                },
                "square": {
                    "title": "Square", "type": "object", "additionalProperties": false, "required": ["kind", "side"],
                    "properties": { "kind": { "const": "square" }, "side": { "type": "number" } }
                },
                "tri": {
                    "title": "Tri", "type": "object", "additionalProperties": false, "required": ["kind", "base"],
                    "properties": { "kind": { "const": "tri" }, "base": { "type": "number" } }
                }
            }
        }`;
        // `circel` contradicts every branch's pin
        const kindTypo = ['shape:', '  kind: circel', '  radius: 3'].join('\n');

        /** A related message at the schema the branch's `$ref` names, from its opening brace to its closing one */
        function relatedInSchema(startLine: number, startCharacter: number, endLine: number, message: string) {
            const range = {start: {line: startLine, character: startCharacter}, end: {line: endLine, character: 17}};
            return {location: {uri: SCHEMA_URI, range}, message};
        }

        it('should give a client that shows related information a line for each branch, at the branch in the schema', () => {
            const diagnostics = assertDiagnosticCount(kindTypo, 1, shapes);

            assert.strictEqual(diagnostics[0].message, 'Value must be one of: "circle", "square", "tri"');
            assert.deepStrictEqual(diagnostics[0].relatedInformation, [
                relatedInSchema(8, 26, 11, 'Circle: kind must be "circle"'),
                relatedInSchema(12, 26, 15, `Square: kind must be "square"; 'radius' is not allowed; missing side`),
                relatedInSchema(16, 23, 19, `Tri: kind must be "tri"; 'radius' is not allowed; missing base`)
            ]);
        });

        it('should point related information at the document where it is about no place in the schema', () => {
            const anonymous = `{ "properties": { "shape": { "oneOf": [false, { "required": ["side"] }] } } }`;
            const diagnostics = assertDiagnosticCount(kindTypo, 1, anonymous);

            assert.deepStrictEqual(diagnostics[0].relatedInformation?.map(related => related.location.uri), [TEST_URI, SCHEMA_URI]);
        });

        it('should give a client that does not show related information the same at the end of the message', () => {
            const plainService = new DiagnosticService(TEST_DISTRIBUTION_ID, false);
            const report = plainService.createDocumentDiagnosticReport(createKsonDocument(kindTypo, shapes));
            const diagnostics = (report as RelatedFullDocumentDiagnosticReport).items;

            assert.strictEqual(diagnostics.length, 1);
            assert.strictEqual(diagnostics[0].relatedInformation, undefined);
            assert.strictEqual(diagnostics[0].message, [
                'Value must be one of: "circle", "square", "tri"',
                'Value matches none of these sub-schemas: (2:3)',
                '- Circle:',
                '    - Value must be exactly equal to "circle" (2:9)',
                '- Square:',
                '    - Value must be exactly equal to "square" (2:9)',
                "    - Additional property 'radius' is not allowed. Allowed properties: kind, side (3:3)",
                '    - Missing required properties: side (2:3)',
                '- Tri:',
                '    - Value must be exactly equal to "tri" (2:9)',
                "    - Additional property 'radius' is not allowed. Allowed properties: kind, base (3:3)",
                '    - Missing required properties: base (2:3)'
            ].join('\n'));
        });
    });
});
