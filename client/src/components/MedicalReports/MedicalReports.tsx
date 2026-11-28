import React, { useCallback, useEffect, useRef, useState } from "react";
import {
    AlertTriangle,
    FileText,
    Image as ImageIcon,
    Loader2,
    RefreshCw,
    Sparkles,
    Trash2,
    Upload,
    ExternalLink,
} from "lucide-react";
import { toast } from "react-toastify";
import { documentService, DOCUMENT_TYPES, type DocumentSource } from "../../services/documentService";
import { getErrorMessage } from "../../utils/errorUtils";
import type { AbnormalValue, MedicalDocument, ReportAnalysis } from "../../types";
import "./MedicalReports.css";

interface MedicalReportsProps {
    source: DocumentSource;
    canUpload?: boolean;
    canDelete?: boolean;
    /** Narrow layout for sidebars */
    compact?: boolean;
    emptyText?: string;
    onCountChange?: (count: number) => void;
}

const POLL_MS = 4000;
const ACCEPT = "application/pdf,image/png,image/jpeg,image/webp";

const FLAG_LABEL: Record<AbnormalValue["flag"], string> = {
    HIGH: "High",
    LOW: "Low",
    ABNORMAL: "Abnormal",
    CRITICAL_HIGH: "Critical high",
    CRITICAL_LOW: "Critical low",
};

const typeLabel = (value: string) => DOCUMENT_TYPES.find((t) => t.value === value)?.label || value;

const formatSize = (bytes: number) =>
    bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;

/** Patient documents with their AI summaries; used by patients and by their doctors. */
export const MedicalReports: React.FC<MedicalReportsProps> = ({
    source,
    canUpload = false,
    canDelete = false,
    compact = false,
    emptyText = "No reports uploaded yet.",
    onCountChange,
}) => {
    const [documents, setDocuments] = useState<MedicalDocument[]>([]);
    const [loading, setLoading] = useState(true);
    const [file, setFile] = useState<File | null>(null);
    const [documentType, setDocumentType] = useState("LAB_REPORT");
    const [description, setDescription] = useState("");
    const [uploading, setUploading] = useState(false);
    const fileInput = useRef<HTMLInputElement>(null);
    const sourceKey = JSON.stringify(source);

    const load = useCallback(async () => {
        try {
            const docs = await documentService.list(JSON.parse(sourceKey) as DocumentSource);
            setDocuments(docs);
            onCountChange?.(docs.length);
        } catch (error) {
            toast.error(getErrorMessage(error, "Failed to load reports"));
        } finally {
            setLoading(false);
        }
    }, [sourceKey, onCountChange]);

    useEffect(() => {
        load();
    }, [load]);

    // Poll while any analysis is still running
    const hasPending = documents.some((d) => d.analysis?.status === "PENDING");
    useEffect(() => {
        if (!hasPending) return;
        const timer = setInterval(load, POLL_MS);
        return () => clearInterval(timer);
    }, [hasPending, load]);

    const handleUpload = async (e: React.FormEvent) => {
        e.preventDefault();
        if (!file) return;
        setUploading(true);
        try {
            const doc = await documentService.upload(file, documentType, description.trim() || undefined);
            setDocuments((prev) => [doc, ...prev]);
            onCountChange?.(documents.length + 1);
            setFile(null);
            setDescription("");
            if (fileInput.current) fileInput.current.value = "";
            toast.success("Report uploaded. The AI summary will appear shortly.");
        } catch (error) {
            toast.error(getErrorMessage(error, "Upload failed"));
        } finally {
            setUploading(false);
        }
    };

    const handleAnalyze = async (id: string) => {
        try {
            const doc = await documentService.analyze(id);
            setDocuments((prev) => prev.map((d) => (d.id === id ? doc : d)));
        } catch (error) {
            toast.error(getErrorMessage(error, "Could not start the analysis"));
        }
    };

    const handleDelete = async (id: string) => {
        if (!window.confirm("Delete this report? This cannot be undone.")) return;
        try {
            await documentService.remove(id);
            setDocuments((prev) => prev.filter((d) => d.id !== id));
            onCountChange?.(documents.length - 1);
        } catch (error) {
            toast.error(getErrorMessage(error, "Delete failed"));
        }
    };

    const handleView = async (id: string) => {
        // Open the tab synchronously (popup blockers), then point it at the authenticated download
        const tab = window.open("", "_blank");
        try {
            const blob = await documentService.fileBlob(id);
            const url = URL.createObjectURL(blob);
            if (tab) tab.location.href = url;
            else window.location.href = url;
        } catch (error) {
            tab?.close();
            toast.error(getErrorMessage(error, "Could not open the file"));
        }
    };

    return (
        <div className={`mr ${compact ? "mr--compact" : ""}`}>
            {canUpload && (
                <form className="mr-upload" onSubmit={handleUpload}>
                    <div className="mr-upload__row">
                        <label className="mr-upload__file">
                            <Upload size={16} />
                            <span>{file ? file.name : "Choose a PDF or photo of your report"}</span>
                            <input
                                ref={fileInput}
                                type="file"
                                accept={ACCEPT}
                                onChange={(e) => setFile(e.target.files?.[0] || null)}
                            />
                        </label>
                        <select
                            className="mr-upload__select"
                            value={documentType}
                            onChange={(e) => setDocumentType(e.target.value)}
                            aria-label="Document type"
                        >
                            {DOCUMENT_TYPES.map((t) => (
                                <option key={t.value} value={t.value}>
                                    {t.label}
                                </option>
                            ))}
                        </select>
                    </div>
                    <input
                        className="mr-upload__input"
                        type="text"
                        maxLength={500}
                        placeholder="Optional note, e.g. Fasting blood test, Nov 2026"
                        value={description}
                        onChange={(e) => setDescription(e.target.value)}
                    />
                    <button type="submit" className="mr-btn mr-btn--primary" disabled={!file || uploading}>
                        {uploading ? <Loader2 size={15} className="mr-spin" /> : <Upload size={15} />}
                        {uploading ? "Uploading..." : "Upload report"}
                    </button>
                    <p className="mr-upload__hint">PDF, PNG, JPEG or WebP up to 10 MB.</p>
                </form>
            )}

            {loading ? (
                <p className="mr-muted">Loading reports...</p>
            ) : documents.length === 0 ? (
                <div className="mr-empty">
                    <FileText size={28} />
                    <p>{emptyText}</p>
                </div>
            ) : (
                <div className="mr-list">
                    {documents.map((doc) => (
                        <div key={doc.id} className="mr-doc" data-testid="medical-report">
                            <div className="mr-doc__head">
                                <div className="mr-doc__icon">
                                    {doc.contentType === "application/pdf" ? <FileText size={18} /> : <ImageIcon size={18} />}
                                </div>
                                <div className="mr-doc__info">
                                    <p className="mr-doc__name" title={doc.fileName}>{doc.fileName}</p>
                                    <p className="mr-doc__meta">
                                        {typeLabel(doc.documentType)} · {formatSize(doc.fileSize)} ·{" "}
                                        {new Date(doc.uploadedAt).toLocaleDateString("en-IN", { day: "numeric", month: "short", year: "numeric" })}
                                    </p>
                                    {doc.description && <p className="mr-doc__desc">{doc.description}</p>}
                                </div>
                                <div className="mr-doc__actions">
                                    <button className="mr-icon-btn" title="Open file" onClick={() => handleView(doc.id)}>
                                        <ExternalLink size={15} />
                                    </button>
                                    {doc.analysis && doc.analysis.status !== "PENDING" && (
                                        <button className="mr-icon-btn" title="Run AI analysis again" onClick={() => handleAnalyze(doc.id)}>
                                            <RefreshCw size={15} />
                                        </button>
                                    )}
                                    {canDelete && (
                                        <button className="mr-icon-btn mr-icon-btn--danger" title="Delete" onClick={() => handleDelete(doc.id)}>
                                            <Trash2 size={15} />
                                        </button>
                                    )}
                                </div>
                            </div>
                            <AnalysisView doc={doc} onRetry={() => handleAnalyze(doc.id)} />
                        </div>
                    ))}
                </div>
            )}
        </div>
    );
};

const AnalysisView: React.FC<{ doc: MedicalDocument; onRetry: () => void }> = ({ doc, onRetry }) => {
    const analysis = doc.analysis;
    if (!analysis) return null;

    if (analysis.status === "PENDING") {
        return (
            <div className="mr-ai mr-ai--pending" data-status="PENDING">
                <Loader2 size={15} className="mr-spin" />
                Analyzing with AI...
            </div>
        );
    }

    if (analysis.status === "FAILED") {
        return (
            <div className="mr-ai mr-ai--failed" data-status="FAILED">
                <AlertTriangle size={15} />
                <span>AI summary unavailable: {analysis.error || "analysis failed"}</span>
                <button className="mr-link" onClick={onRetry}>Retry</button>
            </div>
        );
    }

    return analysis.result ? <AnalysisResult result={analysis.result} /> : null;
};

const AnalysisResult: React.FC<{ result: ReportAnalysis }> = ({ result }) => (
    <div className="mr-ai" data-status="DONE">
        <div className="mr-ai__header">
            <span className="mr-ai__badge">
                <Sparkles size={13} /> AI summary
            </span>
            <span className={`mr-confidence mr-confidence--${result.confidence.toLowerCase()}`} title={result.confidenceReason}>
                {result.confidence.toLowerCase()} confidence
            </span>
        </div>

        {!result.isMedicalReport && (
            <p className="mr-ai__warning">This doesn't look like a medical report.</p>
        )}
        <p className="mr-ai__summary">{result.summary}</p>

        {result.abnormalValues.length > 0 && (
            <div className="mr-ai__section">
                <p className="mr-ai__label">Out-of-range values</p>
                <div className="mr-table-wrap">
                <table className="mr-table">
                    <thead>
                        <tr>
                            <th>Test</th>
                            <th>Result</th>
                            <th>Reference</th>
                            <th>Flag</th>
                        </tr>
                    </thead>
                    <tbody>
                        {result.abnormalValues.map((v, i) => (
                            <tr key={i} title={v.note}>
                                <td>{v.test}</td>
                                <td className="mr-table__value">{v.value}{v.unit ? ` ${v.unit}` : ""}</td>
                                <td>{v.referenceRange || "—"}</td>
                                <td>
                                    <span className={`mr-flag mr-flag--${v.flag.toLowerCase()}`}>{FLAG_LABEL[v.flag]}</span>
                                </td>
                            </tr>
                        ))}
                    </tbody>
                </table>
                </div>
            </div>
        )}

        {result.keyFindings.length > 0 && (
            <div className="mr-ai__section">
                <p className="mr-ai__label">Key findings</p>
                <ul className="mr-ai__list">
                    {result.keyFindings.map((f, i) => <li key={i}>{f}</li>)}
                </ul>
            </div>
        )}

        {result.followUpSuggestions.length > 0 && (
            <div className="mr-ai__section">
                <p className="mr-ai__label">Suggested follow-ups</p>
                <ul className="mr-ai__list">
                    {result.followUpSuggestions.map((f, i) => <li key={i}>{f}</li>)}
                </ul>
            </div>
        )}

        <p className="mr-ai__disclaimer">{result.disclaimer}</p>
    </div>
);
