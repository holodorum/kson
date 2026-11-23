import {ErrorCodes, Position, ResponseError} from 'vscode-languageserver';
import {KsonTooling} from 'kson-tooling';
import {KsonDocument} from '../document/KsonDocument.js';
import {isKsonSchemaDocument} from '../document/KsonSchemaDocument.js';

export const INSTANCE_CONTEXT_METHOD = 'kson/instanceContext';

/** The largest value both an LSP `uinteger` and a Kotlin `Int` can hold */
const MAX_UINTEGER = 2147483647;

/** The response to a {@link INSTANCE_CONTEXT_METHOD} request */
export interface InstanceContext {
    /** The URI of the schema the report was written against */
    schemaUri: string;
    /** The instance pointer the report is about: the one requested, or the one the requested position gives */
    instancePointer: string;
    /** The version of the document the report was written for */
    documentVersion: number;
    /** The report, which starts with `# Instance context` */
    content: string;
}

/**
 * Answers a {@link INSTANCE_CONTEXT_METHOD} request with Kotlin's report of what the schema of an open document
 * requires at one location in it.  The request names the location by an RFC 6901 `instancePointer`, or by a
 * `position`, which stands for the innermost value there.  A schema document is reported on against its metaschema,
 * as for hover.
 *
 * @throws ResponseError with {@link ErrorCodes.InvalidParams} when a parameter is unusable, including when the report
 *   is an `Instance context error:`
 */
export function instanceContext(params: unknown, lookup: (uri: string) => KsonDocument | undefined): InstanceContext {
    const request = checked(params);
    const document = lookup(request.uri) ?? invalid('The document must be open');
    const schema = isKsonSchemaDocument(document)
        ? document.getMetaSchemaToolingDocument()
        : document.getSchemaToolingDocument();
    const schemaDocument = isKsonSchemaDocument(document)
        ? document.getMetaSchemaDocument()
        : document.getSchemaDocument();
    if (!schema || !schemaDocument) invalid('No schema is configured for this document');

    const tooling = KsonTooling.getInstance();
    const instancePointer = request.position === undefined
        ? request.instancePointer
        : tooling.getInstancePointerAtLocation(document.getToolingDocument(), request.position.line, request.position.character);
    const content = tooling.getInstanceContext(document.getToolingDocument(), schema, instancePointer, request.maxBytes);
    if (content.startsWith('Instance context error:')) invalid(content);
    return {schemaUri: schemaDocument.uri, instancePointer, documentVersion: document.version, content};
}

/** A request's parameters, with exactly one of `instancePointer` and `position` */
interface InstanceContextRequest {
    uri: string;
    instancePointer?: string;
    position?: Position;
    maxBytes: number;
}

/** Returns `params` as a request, or throws if a parameter is missing, unknown or of the wrong type */
function checked(params: unknown): InstanceContextRequest {
    if (!isRecord(params)) invalid('Expected instance context parameters');
    const {textDocument, instancePointer, position, maxBytes = 8000, ...unknown} = params;
    if (Object.keys(unknown).length > 0) invalid(`Unknown instance context parameter: ${Object.keys(unknown).join(', ')}`);
    if (!isRecord(textDocument) || typeof textDocument.uri !== 'string') invalid('textDocument.uri is required');
    const unknownInTextDocument = Object.keys(textDocument).filter(key => key !== 'uri');
    if (unknownInTextDocument.length > 0) invalid(`Unknown textDocument parameter: ${unknownInTextDocument.join(', ')}`);
    if ((instancePointer === undefined) === (position === undefined)) invalid('Pass exactly one of instancePointer and position');
    if (instancePointer !== undefined && (typeof instancePointer !== 'string' || instancePointer.length > 4096)) {
        invalid('instancePointer must be a JSON Pointer of at most 4096 characters');
    }
    if (position !== undefined && !isPosition(position)) invalid('position must be {line, character} with zero-based integers');
    if (!isUinteger(maxBytes) || maxBytes < 256 || maxBytes > 16000) invalid('maxBytes must be an integer from 256 to 16000');
    return {
        uri: textDocument.uri as string,
        instancePointer: instancePointer as string | undefined,
        position: position as Position | undefined,
        maxBytes
    };
}

function isRecord(value: unknown): value is Record<string, unknown> {
    return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isPosition(value: unknown): value is Position {
    return isRecord(value) && Object.keys(value).sort().join() === 'character,line'
        && isUinteger(value.line) && isUinteger(value.character);
}

function isUinteger(value: unknown): value is number {
    return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= MAX_UINTEGER;
}

function invalid(message: string): never {
    throw new ResponseError(ErrorCodes.InvalidParams, message);
}
