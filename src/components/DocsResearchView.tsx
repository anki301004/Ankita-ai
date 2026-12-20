import React, { useMemo, useRef, useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import {
  Copy,
  Download,
  ExternalLink,
  FileText,
  Globe,
  Loader2,
  Search,
  Trash2,
  Upload,
} from "lucide-react";
import { formatBytes } from "../lib/deviceMetrics";

interface IndexedFile {
  id: string;
  name: string;
  size: number;
  mimeType: string;
  hash: string;
  base64Data?: string;
  textContent?: string;
  addedAt: number;
}

interface ResearchSource {
  url: string;
  title?: string;
}

interface DocsResearchViewProps {
  defaultLanguage?: string;
  onNotify: (msg: string) => void;
  onLogAction: (tool: string, input: string, output: string, status: "ok" | "error") => void;
}

async function computeSha256Hex(buffer: ArrayBuffer): Promise<string> {
  try {
    const digest = await crypto.subtle.digest("SHA-256", buffer);
    return Array.from(new Uint8Array(digest))
      .map((b) => b.toString(16).padStart(2, "0"))
      .join("");
  } catch {
    return `${buffer.byteLength}-${Date.now()}`;
  }
}

export function DocsResearchView({
  defaultLanguage = "english",
  onNotify,
  onLogAction,
}: DocsResearchViewProps) {
  const [section, setSection] = useState<"docs" | "research">("docs");

  // File & Document AI
  const [files, setFiles] = useState<IndexedFile[]>([]);
  const [fileSearch, setFileSearch] = useState("");
  const [selectedFileId, setSelectedFileId] = useState<string | null>(null);
  const [docTask, setDocTask] = useState<
    "summarize" | "ocr" | "translate" | "actions" | "convert_md" | "convert_csv" | "flashcards"
  >("summarize");
  const [targetLang, setTargetLang] = useState("Hindi");
  const [pastedText, setPastedText] = useState("");
  const [docLoading, setDocLoading] = useState(false);
  const [docOutput, setDocOutput] = useState("");
  const [docError, setDocError] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  // Deep Research
  const [researchQuery, setResearchQuery] = useState("");
  const [researchDepth, setResearchDepth] = useState<"quick" | "deep" | "compare">("deep");
  const [researchLoading, setResearchLoading] = useState(false);
  const [researchAnswer, setResearchAnswer] = useState("");
  const [researchSources, setResearchSources] = useState<ResearchSource[]>([]);
  const [researchError, setResearchError] = useState<string | null>(null);

  const duplicateHashes = useMemo(() => {
    const counts = new Map<string, number>();
    for (const f of files) {
      counts.set(f.hash, (counts.get(f.hash) ?? 0) + 1);
    }
    const dups = new Set<string>();
    for (const [hash, count] of counts.entries()) {
      if (count > 1) dups.add(hash);
    }
    return dups;
  }, [files]);

  const filteredFiles = useMemo(() => {
    const q = fileSearch.trim().toLowerCase();
    if (!q) return files;
    return files.filter((f) => f.name.toLowerCase().includes(q));
  }, [files, fileSearch]);

  const selectedFile = files.find((f) => f.id === selectedFileId) ?? null;

  const handleFilesAdded = async (fileList: FileList | null) => {
    if (!fileList || fileList.length === 0) return;
    const added: IndexedFile[] = [];
    for (const file of Array.from(fileList)) {
      if (file.size > 4.5 * 1024 * 1024) {
        onNotify(`${file.name} exceeds 4.5 MB limit.`);
        continue;
      }
      const buffer = await file.arrayBuffer();
      const hash = await computeSha256Hex(buffer);
      const isText =
        file.type.startsWith("text/") ||
        /\.(txt|md|csv|json|log)$/i.test(file.name);
      if (isText) {
        const text = new TextDecoder().decode(buffer);
        added.push({
          id: `f-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          name: file.name,
          size: file.size,
          mimeType: file.type || "text/plain",
          hash,
          textContent: text,
          addedAt: Date.now(),
        });
      } else {
        const bytes = new Uint8Array(buffer);
        let binary = "";
        for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
        added.push({
          id: `f-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          name: file.name,
          size: file.size,
          mimeType: file.type || "application/pdf",
          hash,
          base64Data: btoa(binary),
          addedAt: Date.now(),
        });
      }
    }
    if (added.length > 0) {
      setFiles((prev) => [...added, ...prev]);
      setSelectedFileId(added[0].id);
      const dupCount = added.filter((a) => files.some((f) => f.hash === a.hash)).length;
      onNotify(
        dupCount > 0
          ? `Added ${added.length} file(s) — ${dupCount} duplicate detected via SHA-256.`
          : `Added ${added.length} file(s) for analysis.`
      );
    }
  };

  const handleRunDocTask = async () => {
    if (!selectedFile && !pastedText.trim()) {
      setDocError("Upload/select a file or paste document text first.");
      return;
    }
    setDocLoading(true);
    setDocError(null);
    try {
      const res = await fetch("/api/document/analyze", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          task: docTask,
          targetLanguage: targetLang,
          fileName: selectedFile?.name || "pasted-document.txt",
          mimeType: selectedFile?.mimeType,
          base64Data: selectedFile?.base64Data,
          textContent: selectedFile?.textContent ?? pastedText.trim(),
        }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.error || "Document task failed.");
      setDocOutput(String(data.result || ""));
      onLogAction(
        "document_ai",
        `${docTask}: ${selectedFile?.name || "pasted"}`,
        "Processed successfully",
        "ok"
      );
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Could not process document.";
      setDocError(msg);
      onLogAction("document_ai", docTask, msg, "error");
    } finally {
      setDocLoading(false);
    }
  };

  const handleDownloadOutput = () => {
    if (!docOutput) return;
    const ext = docTask === "convert_csv" ? "csv" : "md";
    const blob = new Blob([docOutput], {
      type: ext === "csv" ? "text/csv;charset=utf-8" : "text/markdown;charset=utf-8",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `ankita-output.${ext}`;
    a.click();
    URL.revokeObjectURL(url);
    onNotify(`Downloaded ankita-output.${ext}`);
  };

  const handleRunResearch = async (e: React.FormEvent) => {
    e.preventDefault();
    const q = researchQuery.trim();
    if (!q) return;
    setResearchLoading(true);
    setResearchError(null);
    setResearchAnswer("");
    setResearchSources([]);
    try {
      const res = await fetch("/api/research/deep", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          query: q,
          depth: researchDepth,
          language: defaultLanguage,
        }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.error || "Research failed.");
      setResearchAnswer(String(data.answer || ""));
      setResearchSources(Array.isArray(data.sources) ? data.sources : []);
      onLogAction("deep_research", q.slice(0, 100), `${(data.sources ?? []).length} cited sources`, "ok");
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Research error.";
      setResearchError(msg);
      onLogAction("deep_research", q.slice(0, 100), msg, "error");
    } finally {
      setResearchLoading(false);
    }
  };

  return (
    <div className="h-full overflow-y-auto bg-[#F6F7F9] px-4 py-6 subtle-scroll dark:bg-[#05070D] sm:px-6 lg:px-8">
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
          <div>
            <h1 className="font-display text-2xl font-semibold tracking-tight text-[#141923] dark:text-[#EDF2FA]">
              Docs AI &amp; Deep Research
            </h1>
            <p className="mt-1 text-sm text-[#525C6E] dark:text-[#94A3B8]">
              SHA-256 duplicate detection, PDF/image OCR, summarization, conversion, and source-cited web research.
            </p>
          </div>
          <div className="inline-flex rounded-xl border border-[#DDE2E8] bg-white p-1 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <button
              type="button"
              onClick={() => setSection("docs")}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-3.5 text-xs font-medium ${
                section === "docs"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
              }`}
            >
              File &amp; Document AI
            </button>
            <button
              type="button"
              onClick={() => setSection("research")}
              className={`min-h-[38px] whitespace-nowrap rounded-lg px-3.5 text-xs font-medium ${
                section === "research"
                  ? "bg-[#0F5C6E] text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                  : "text-[#525C6E] hover:text-[#141923] dark:text-[#94A3B8] dark:hover:text-[#EDF2FA]"
              }`}
            >
              Internet Research
            </button>
          </div>
        </div>

        {section === "docs" ? (
          <div className="grid grid-cols-1 gap-5 lg:grid-cols-5">
            {/* File Library */}
            <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 lg:col-span-2 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex items-center justify-between">
                <h2 className="font-display text-sm font-semibold text-[#141923] dark:text-[#EDF2FA]">
                  Files ({files.length})
                </h2>
                <button
                  type="button"
                  onClick={() => fileInputRef.current?.click()}
                  className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg bg-[#0F5C6E] px-3 text-xs font-medium text-white dark:bg-[#22D3EE] dark:text-[#05070D]"
                >
                  <Upload className="h-3.5 w-3.5" />
                  <span>Add Files</span>
                </button>
                <input
                  ref={fileInputRef}
                  type="file"
                  multiple
                  accept=".pdf,.txt,.md,.csv,.json,image/*"
                  onChange={(e) => {
                    void handleFilesAdded(e.target.files);
                    e.target.value = "";
                  }}
                  className="hidden"
                />
              </div>

              {duplicateHashes.size > 0 && (
                <p className="rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-xs text-amber-700 dark:text-amber-300">
                  Duplicate content detected by SHA-256 hash. Highlighted items can be safely removed.
                </p>
              )}

              <div className="relative">
                <Search className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-[#94A3B8]" />
                <input
                  type="text"
                  value={fileSearch}
                  onChange={(e) => setFileSearch(e.target.value)}
                  placeholder="Search uploaded files..."
                  className="min-h-[38px] w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] pr-3 pl-9 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                />
              </div>

              <div className="max-h-56 space-y-2 overflow-y-auto subtle-scroll">
                {filteredFiles.length === 0 ? (
                  <p className="py-6 text-center text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    Upload PDFs, screenshots, TXT, Markdown, or CSV files — or paste text on the right.
                  </p>
                ) : (
                  filteredFiles.map((f) => {
                    const isDup = duplicateHashes.has(f.hash);
                    const active = f.id === selectedFileId;
                    return (
                      <div
                        key={f.id}
                        className={`flex items-center justify-between gap-2 rounded-xl border px-3 py-2 text-xs transition-colors ${
                          active
                            ? "border-[#0F5C6E] bg-[#E6F2F4]/60 dark:border-[#22D3EE] dark:bg-[#121A2B]"
                            : "border-[#EDF0F4] dark:border-[#1E2940]"
                        }`}
                      >
                        <button
                          type="button"
                          onClick={() => setSelectedFileId(f.id)}
                          className="min-w-0 flex-1 text-left"
                        >
                          <p className="truncate font-medium text-[#141923] dark:text-[#EDF2FA]">
                            {f.name}
                          </p>
                          <p className="font-mono text-[11px] text-[#525C6E] dark:text-[#94A3B8]">
                            {formatBytes(f.size)}
                            {isDup ? " · Duplicate" : ""}
                          </p>
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            setFiles((prev) => prev.filter((item) => item.id !== f.id));
                            if (selectedFileId === f.id) setSelectedFileId(null);
                          }}
                          aria-label={`Remove ${f.name}`}
                          className="p-1.5 text-[#525C6E] hover:text-rose-500 dark:text-[#94A3B8]"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                        </button>
                      </div>
                    );
                  })
                )}
              </div>

              <div>
                <label className="text-xs font-medium text-[#525C6E] dark:text-[#94A3B8]">
                  Or paste raw text
                </label>
                <textarea
                  rows={4}
                  value={pastedText}
                  onChange={(e) => {
                    setPastedText(e.target.value);
                    if (e.target.value.trim()) setSelectedFileId(null);
                  }}
                  placeholder="Paste notes, email, contract, or article text..."
                  className="mt-1.5 w-full rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] p-3 text-xs text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                />
              </div>
            </section>

            {/* Processor & Output */}
            <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 lg:col-span-3 dark:border-[#1E2940] dark:bg-[#0B101B]">
              <div className="flex flex-wrap gap-2">
                {(
                  [
                    ["summarize", "Summarize"],
                    ["ocr", "OCR Extract"],
                    ["translate", "Translate"],
                    ["actions", "Action Items"],
                    ["convert_md", "To Markdown"],
                    ["convert_csv", "To CSV"],
                    ["flashcards", "Flashcards"],
                  ] as const
                ).map(([id, label]) => (
                  <button
                    key={id}
                    type="button"
                    onClick={() => setDocTask(id)}
                    className={`min-h-[34px] rounded-lg border px-3 text-xs font-medium whitespace-nowrap ${
                      docTask === id
                        ? "border-[#0F5C6E] bg-[#E6F2F4] text-[#0F5C6E] dark:border-[#22D3EE] dark:bg-[#121A2B] dark:text-[#22D3EE]"
                        : "border-[#DDE2E8] text-[#525C6E] dark:border-[#1E2940] dark:text-[#94A3B8]"
                    }`}
                  >
                    {label}
                  </button>
                ))}
              </div>

              {docTask === "translate" && (
                <div className="flex items-center gap-2">
                  <label className="text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    Target language:
                  </label>
                  <select
                    value={targetLang}
                    onChange={(e) => setTargetLang(e.target.value)}
                    className="min-h-[36px] rounded-lg border border-[#DDE2E8] bg-[#F6F7F9] px-2.5 text-xs text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
                  >
                    <option>Hindi</option>
                    <option>Hinglish</option>
                    <option>English</option>
                    <option>Bengali</option>
                    <option>Marathi</option>
                    <option>Tamil</option>
                    <option>Spanish</option>
                  </select>
                </div>
              )}

              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={() => void handleRunDocTask()}
                  disabled={docLoading}
                  className="inline-flex min-h-[42px] items-center gap-2 rounded-xl bg-[#0F5C6E] px-5 text-sm font-medium text-white hover:bg-[#0B4654] disabled:opacity-45 dark:bg-[#22D3EE] dark:text-[#05070D]"
                >
                  {docLoading ? <Loader2 className="h-4 w-4 animate-spin" /> : <FileText className="h-4 w-4" />}
                  <span>{docLoading ? "Processing..." : "Run Document AI"}</span>
                </button>
                {docOutput && (
                  <>
                    <button
                      type="button"
                      onClick={() => {
                        void navigator.clipboard?.writeText(docOutput);
                        onNotify("Copied output");
                      }}
                      className="inline-flex min-h-[42px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] px-3.5 text-xs font-medium text-[#141923] dark:border-[#1E2940] dark:text-[#EDF2FA]"
                    >
                      <Copy className="h-3.5 w-3.5" />
                      <span>Copy</span>
                    </button>
                    <button
                      type="button"
                      onClick={handleDownloadOutput}
                      className="inline-flex min-h-[42px] items-center gap-1.5 rounded-xl border border-[#DDE2E8] px-3.5 text-xs font-medium text-[#141923] dark:border-[#1E2940] dark:text-[#EDF2FA]"
                    >
                      <Download className="h-3.5 w-3.5" />
                      <span>Download</span>
                    </button>
                  </>
                )}
              </div>

              {docError && (
                <p className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-700 dark:text-rose-300">
                  {docError}
                </p>
              )}

              <div className="min-h-[240px] rounded-xl border border-[#EDF0F4] bg-[#F6F7F9] p-4 dark:border-[#1E2940] dark:bg-[#05070D]">
                {docOutput ? (
                  <div className="ankita-prose text-sm">
                    <ReactMarkdown remarkPlugins={[remarkGfm]}>{docOutput}</ReactMarkdown>
                  </div>
                ) : (
                  <p className="py-16 text-center text-xs text-[#525C6E] dark:text-[#94A3B8]">
                    Select a file or paste text, pick a task, and run Document AI.
                  </p>
                )}
              </div>
            </section>
          </div>
        ) : (
          <section className="space-y-4 rounded-2xl border border-[#DDE2E8] bg-white p-5 dark:border-[#1E2940] dark:bg-[#0B101B]">
            <form onSubmit={(e) => void handleRunResearch(e)} className="flex flex-col gap-3 sm:flex-row">
              <input
                type="text"
                value={researchQuery}
                onChange={(e) => setResearchQuery(e.target.value)}
                placeholder="Ask for deep research, latest news, product comparison, or paste any public URL..."
                className="min-h-[46px] flex-1 rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-4 text-sm text-[#141923] focus:border-[#0F5C6E] focus:outline-none dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA] dark:focus:border-[#22D3EE]"
              />
              <select
                value={researchDepth}
                onChange={(e) => setResearchDepth(e.target.value as "quick" | "deep" | "compare")}
                className="min-h-[46px] rounded-xl border border-[#DDE2E8] bg-[#F6F7F9] px-3 text-sm text-[#141923] dark:border-[#1E2940] dark:bg-[#05070D] dark:text-[#EDF2FA]"
              >
                <option value="deep">Deep Research</option>
                <option value="compare">Compare Table</option>
                <option value="quick">Quick Answer</option>
              </select>
              <button
                type="submit"
                disabled={researchLoading}
                className="inline-flex min-h-[46px] shrink-0 items-center justify-center gap-2 rounded-xl bg-gradient-to-r from-[#0891B2] to-[#7C3AED] px-5 text-sm font-medium text-white disabled:opacity-50"
              >
                {researchLoading ? <Loader2 className="h-4 w-4 animate-spin" /> : <Globe className="h-4 w-4" />}
                <span>{researchLoading ? "Researching..." : "Research"}</span>
              </button>
            </form>

            {researchError && (
              <p className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-700 dark:text-rose-300">
                {researchError}
              </p>
            )}

            <div className="min-h-[240px] rounded-xl border border-[#EDF0F4] bg-[#F6F7F9] p-5 dark:border-[#1E2940] dark:bg-[#05070D]">
              {researchAnswer ? (
                <div className="space-y-4">
                  <div className="ankita-prose text-sm">
                    <ReactMarkdown remarkPlugins={[remarkGfm]}>{researchAnswer}</ReactMarkdown>
                  </div>
                  {researchSources.length > 0 && (
                    <div className="border-t border-[#DDE2E8] pt-3 dark:border-[#1E2940]">
                      <p className="text-xs font-semibold text-[#525C6E] dark:text-[#94A3B8]">
                        Cited Sources ({researchSources.length})
                      </p>
                      <div className="mt-2 flex flex-wrap gap-2">
                        {researchSources.map((src) => (
                          <a
                            key={src.url}
                            href={src.url}
                            target="_blank"
                            rel="noopener noreferrer"
                            className="inline-flex items-center gap-1.5 rounded-lg border border-[#DDE2E8] bg-white px-2.5 py-1.5 text-xs text-[#0F5C6E] hover:border-[#0F5C6E] dark:border-[#1E2940] dark:bg-[#0B101B] dark:text-[#22D3EE]"
                          >
                            <ExternalLink className="h-3 w-3 shrink-0" />
                            <span className="max-w-[240px] truncate">{src.title || src.url}</span>
                          </a>
                        ))}
                      </div>
                    </div>
                  )}
                </div>
              ) : (
                <p className="py-16 text-center text-xs text-[#525C6E] dark:text-[#94A3B8]">
                  Powered by live Google Search &amp; URL Context grounding — every claim is cited.
                </p>
              )}
            </div>
          </section>
        )}
      </div>
    </div>
  );
}
