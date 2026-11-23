import {
    Diagnostic,
    DiagnosticSeverity,
    DocumentDiagnosticReport,
    DocumentUri,
    Range,
    RelatedFullDocumentDiagnosticReport
} from 'vscode-languageserver';
import {KsonDocument} from '../document/KsonDocument';
import {isKsonSchemaDocument} from '../document/KsonSchemaDocument';
import {KsonTooling, DiagnosticMessage, DiagnosticSeverity as KtSeverity, Range as KtRange} from 'kson-tooling';

/**
 * Service responsible for providing diagnostic information for Kson documents.
 * Delegates to Kotlin's KsonTooling for validation.
 */
export class DiagnosticService {

    /**
     * @param relatedInformationSupport Whether the client shows a diagnostic's related information.  Only then do
     *   diagnostics carry it; every other client reads it at the end of the diagnostic's message.
     */
    constructor(private readonly distributionId: string, private readonly relatedInformationSupport: boolean) {}

    createDocumentDiagnosticReport(document: KsonDocument | null | undefined): DocumentDiagnosticReport {
        const diagnostics = document ? this.getDiagnostics(document) : [];
        return {
            kind: 'full',
            items: diagnostics
        } as RelatedFullDocumentDiagnosticReport;
    }

    private getDiagnostics(document: KsonDocument): Diagnostic[] {
        const toolingDoc = document.getToolingDocument();
        const schemaToolingDoc = isKsonSchemaDocument(document)
            ? document.getMetaSchemaToolingDocument()
            : document.getSchemaToolingDocument();

        const messages = KsonTooling.getInstance()
            .validateDocument(toolingDoc, schemaToolingDoc ?? null)
            .asJsReadonlyArrayView();

        return messages.map(msg => this.toDiagnostic(msg, document.uri));
    }

    private toDiagnostic(msg: DiagnosticMessage, uri: DocumentUri): Diagnostic {
        const diagnostic: Diagnostic = {
            range: toRange(msg.range),
            severity: msg.severity === KtSeverity.ERROR
                ? DiagnosticSeverity.Error
                : DiagnosticSeverity.Warning,
            source: this.distributionId,
            message: this.relatedInformationSupport ? msg.message : msg.messageWithRelatedInformation
        };
        const relatedInformation = msg.relatedInformation.asJsReadonlyArrayView();
        if (this.relatedInformationSupport && relatedInformation.length > 0) {
            diagnostic.relatedInformation = relatedInformation.map(related => ({
                location: {uri, range: toRange(related.range)},
                message: related.message
            }));
        }
        return diagnostic;
    }
}

function toRange(range: KtRange): Range {
    return {
        start: {line: range.startLine, character: range.startColumn},
        end: {line: range.endLine, character: range.endColumn}
    };
}
