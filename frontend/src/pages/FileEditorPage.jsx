import {
  Component,
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react'
import {
  Archive,
  Cloud,
  Download,
  File,
  FileCode2,
  FileText,
  Info,
  LayoutDashboard,
  LogOut,
  RefreshCw,
  RotateCcw,
  RotateCw,
  Save,
  Search,
  ScanText,
  X,
} from 'lucide-react'
import { NavLink, useNavigate } from 'react-router-dom'
import {
  compressFile,
  downloadFile,
  getFileContent,
  getFiles,
  saveFileContent,
  saveTextFile,
} from '../api/files'
import { getApiErrorMessage } from '../api/errors'
import { useAuth } from '../hooks/useAuth'

const MonacoEditor = lazy(() => import('@monaco-editor/react'))
const MAX_EDITABLE_BYTES = 5 * 1024 * 1024
const ZIP_OPTIONS_THRESHOLD = 50 * 1024 * 1024
const IMAGE_EXTENSIONS = new Set([
  '3fr', 'arw', 'avif', 'bmp', 'cr2', 'cr3', 'dng', 'erf', 'gif',
  'heic', 'heif', 'ico', 'jfif', 'jpeg', 'jpg', 'kdc', 'mos', 'mrw',
  'nef', 'nrw', 'orf', 'pef', 'png', 'raf', 'raw', 'rw2', 'srw', 'svg',
  'tif', 'tiff', 'webp',
])
const GENERIC_MIME_TYPES = new Set([
  '',
  'application/octet-stream',
  'binary/octet-stream',
])

const TEXT_FORMATS = {
  txt: { label: 'Plain text', language: 'plaintext', mime: 'text/plain;charset=UTF-8' },
  md: { label: 'Markdown', language: 'markdown', mime: 'text/markdown;charset=UTF-8' },
  csv: { label: 'CSV', language: 'plaintext', mime: 'text/csv;charset=UTF-8' },
  json: { label: 'JSON', language: 'json', mime: 'application/json;charset=UTF-8' },
  xml: { label: 'XML', language: 'xml', mime: 'application/xml;charset=UTF-8' },
  html: { label: 'HTML source', language: 'html', mime: 'text/html;charset=UTF-8' },
  css: { label: 'CSS', language: 'css', mime: 'text/css;charset=UTF-8' },
  js: { label: 'JavaScript', language: 'javascript', mime: 'text/javascript;charset=UTF-8' },
  jsx: { label: 'JSX', language: 'javascript', mime: 'text/jsx;charset=UTF-8' },
  java: { label: 'Java', language: 'java', mime: 'text/x-java-source;charset=UTF-8' },
  py: { label: 'Python', language: 'python', mime: 'text/x-python;charset=UTF-8' },
  sql: { label: 'SQL', language: 'sql', mime: 'application/sql;charset=UTF-8' },
  yaml: { label: 'YAML', language: 'yaml', mime: 'text/yaml;charset=UTF-8' },
  yml: { label: 'YAML', language: 'yaml', mime: 'text/yaml;charset=UTF-8' },
  properties: { label: 'Properties', language: 'ini', mime: 'text/plain;charset=UTF-8' },
}

const ACCEPTED_MIME_TYPES = {
  txt: ['text/plain'],
  md: ['text/markdown', 'text/plain'],
  csv: ['text/csv', 'text/plain', 'application/csv'],
  json: ['application/json', 'text/json', 'text/plain'],
  xml: ['application/xml', 'text/xml', 'text/plain'],
  html: ['text/html', 'text/plain'],
  css: ['text/css', 'text/plain'],
  js: ['text/javascript', 'application/javascript', 'application/x-javascript', 'text/plain'],
  jsx: ['text/jsx', 'text/javascript', 'application/javascript', 'text/plain'],
  java: ['text/x-java-source', 'text/x-java', 'text/java', 'text/plain'],
  py: ['text/x-python', 'text/python', 'text/plain'],
  sql: ['application/sql', 'text/sql', 'text/plain'],
  yaml: ['text/yaml', 'application/yaml', 'application/x-yaml', 'text/x-yaml', 'text/plain'],
  yml: ['text/yaml', 'application/yaml', 'application/x-yaml', 'text/x-yaml', 'text/plain'],
  properties: ['text/plain', 'text/x-java-properties'],
}

function getFileType(file) {
  const filename = String(file.originalFilename || '')
  const separator = filename.lastIndexOf('.')
  const extension = separator < 0 ? '' : filename.slice(separator + 1).toLowerCase()
  const format = TEXT_FORMATS[extension]
  if (!format) {
    return { editable: false, label: extension ? `${extension.toUpperCase()} (download only)` : 'Unknown type' }
  }

  const mime = String(file.contentType || '').split(';')[0].trim().toLowerCase()
  if (!GENERIC_MIME_TYPES.has(mime) && !ACCEPTED_MIME_TYPES[extension].includes(mime)) {
    return { editable: false, label: `${format.label} (MIME type mismatch)` }
  }
  if (Number(file.fileSize) > MAX_EDITABLE_BYTES) {
    return { editable: false, label: `${format.label} (over 5 MiB edit limit)` }
  }

  return { editable: true, label: format.label, language: format.language, extension }
}

function isImageFile(file) {
  const contentType = String(file.contentType || '').toLowerCase()
  const filename = String(file.originalFilename || '')
  const separator = filename.lastIndexOf('.')
  const extension = separator < 0 ? '' : filename.slice(separator + 1).toLowerCase()
  return contentType.startsWith('image/') || IMAGE_EXTENSIONS.has(extension)
}

function formatBytes(bytes) {
  const value = Number(bytes)
  if (!Number.isFinite(value) || value <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const index = Math.min(Math.floor(Math.log(value) / Math.log(1024)), units.length - 1)
  return `${(value / 1024 ** index).toFixed(index === 0 ? 0 : 2)} ${units[index]}`
}

function formatDate(value) {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : date.toLocaleString()
}

function validateFilename(filename) {
  const value = filename.trim()
  if (!value || value === '.' || value === '..') return 'Enter a filename.'
  if (/[\\/:*?"<>|]/.test(value)) return 'The filename contains unsupported characters.'
  const separator = value.lastIndexOf('.')
  const extension = separator < 0 ? '' : value.slice(separator + 1).toLowerCase()
  if (!TEXT_FORMATS[extension]) return 'Choose a supported text-file extension.'
  return ''
}

async function getEditorErrorMessage(error) {
  const responseData = error?.response?.data
  if (responseData instanceof Blob) {
    const body = await responseData.text()
    try {
      const parsed = JSON.parse(body)
      const message = parsed.detail || parsed.message || parsed.error
      if (
        typeof message === 'string'
        && message.trim()
        && message.trim().toLowerCase() !== 'internal server error'
      ) {
        return message
      }
    } catch (parseError) {
      if (!(parseError instanceof SyntaxError)) throw parseError
    }
  }
  return getApiErrorMessage(error)
}

function startDownload(blob, filename) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename || 'download'
  document.body.appendChild(link)
  link.click()
  link.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

class EditorErrorBoundary extends Component {
  state = { hasError: false }

  static getDerivedStateFromError() {
    return { hasError: true }
  }

  render() {
    if (this.state.hasError) {
      return (
        <div className="editor-error-state" role="alert">
          Monaco could not initialize. Close this file and try again.
        </div>
      )
    }
    return this.props.children
  }
}

export default function FileEditorPage() {
  const { user, logout } = useAuth()
  const navigate = useNavigate()
  const editorRef = useRef(null)
  const openRequestRef = useRef(0)
  const [editorReady, setEditorReady] = useState(false)
  const [files, setFiles] = useState([])
  const [loading, setLoading] = useState(true)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [search, setSearch] = useState('')
  const [filter, setFilter] = useState('all')
  const [selectedFile, setSelectedFile] = useState(null)
  const [mode, setMode] = useState('')
  const [content, setContent] = useState('')
  const [savedContent, setSavedContent] = useState('')
  const [etag, setEtag] = useState('')
  const [conflict, setConflict] = useState(false)
  const [saveAsOpen, setSaveAsOpen] = useState(false)
  const [saveAsName, setSaveAsName] = useState('')
  const [saveAsError, setSaveAsError] = useState('')
  const [compressionFile, setCompressionFile] = useState(null)
  const [compressionLevel, setCompressionLevel] = useState(6)

  const loadFiles = useCallback(async (showLoading = true) => {
    if (showLoading) setLoading(true)
    setError('')
    try {
      const { data } = await getFiles()
      const nextFiles = Array.isArray(data) ? data : []
      setFiles(nextFiles)
      return nextFiles
    } catch (requestError) {
      setError(await getEditorErrorMessage(requestError))
      return []
    } finally {
      if (showLoading) setLoading(false)
    }
  }, [])

  useEffect(() => {
    const timer = window.setTimeout(() => {
      void loadFiles()
    }, 0)
    return () => window.clearTimeout(timer)
  }, [loadFiles])

  const selectedType = selectedFile ? getFileType(selectedFile) : null
  const isDirty = mode === 'text' && content !== savedContent
  const visibleFiles = useMemo(() => files.filter((file) => {
    const type = getFileType(file)
    const matchesSearch = String(file.originalFilename || '')
      .toLowerCase()
      .includes(search.trim().toLowerCase())
    return matchesSearch
      && (filter === 'all' || (filter === 'text' ? type.editable : !type.editable))
  }), [files, filter, search])

  async function openFile(file) {
    const requestId = openRequestRef.current + 1
    openRequestRef.current = requestId
    const type = getFileType(file)
    setSelectedFile(file)
    setMode(type.editable ? 'text' : 'unsupported')
    setEditorReady(false)
    setContent('')
    setSavedContent('')
    setEtag('')
    setConflict(false)
    setError('')
    setNotice('')

    if (!type.editable) return

    setBusy(true)
    try {
      const response = await getFileContent(file.id)
      const responseEtag = response.headers.etag
      const loadedText = new TextDecoder('utf-8', { fatal: true })
        .decode(await response.data.arrayBuffer())
      if (requestId !== openRequestRef.current) return
      if (!responseEtag) throw new Error('The server did not return a file version.')
      setContent(loadedText)
      setSavedContent(loadedText)
      setEtag(responseEtag)
    } catch (requestError) {
      if (requestId !== openRequestRef.current) return
      if (requestError instanceof TypeError) {
        setError('This file is not valid UTF-8 text and cannot be safely edited.')
      } else {
        setError(await getEditorErrorMessage(requestError))
      }
      setMode('error')
    } finally {
      if (requestId === openRequestRef.current) setBusy(false)
    }
  }

  function closeEditor() {
    if (isDirty && !window.confirm('Discard your unsaved changes?')) return
    openRequestRef.current += 1
    setSelectedFile(null)
    setEditorReady(false)
    setMode('')
    setContent('')
    setSavedContent('')
    setEtag('')
    setConflict(false)
    setError('')
  }

  async function handleDownload(file) {
    setBusy(true)
    setError('')
    try {
      const { data } = await downloadFile(file.id)
      startDownload(data, file.originalFilename)
      setNotice(`Download started for "${file.originalFilename}".`)
    } catch (requestError) {
      setError(await getEditorErrorMessage(requestError))
    } finally {
      setBusy(false)
    }
  }

  function openCompressionOptions(file) {
    setCompressionFile(file)
    setCompressionLevel(6)
    setError('')
    setNotice('')
  }

  async function handleCompress() {
    if (!compressionFile) return
    setBusy(true)
    setError('')
    setNotice('')
    try {
      const { data: compressedFile } = await compressFile(
        compressionFile.id,
        compressionLevel,
      )
      await loadFiles(false)
      setNotice(
        `Created "${compressedFile.originalFilename}" (${formatBytes(compressionFile.fileSize)} → ${formatBytes(compressedFile.fileSize)}). The original was kept.`,
      )
      setCompressionFile(null)
    } catch (requestError) {
      setError(await getEditorErrorMessage(requestError))
    } finally {
      setBusy(false)
    }
  }

  async function refreshSelectedFile(fileId) {
    const currentFiles = await loadFiles(false)
    const refreshed = currentFiles.find((file) => file.id === fileId)
    if (refreshed) setSelectedFile(refreshed)
  }

  async function handleSave() {
    if (!selectedFile || !etag || !isDirty) return
    setBusy(true)
    setError('')
    setNotice('')
    setConflict(false)
    try {
      const bytes = new TextEncoder().encode(content)
      const response = await saveFileContent(
        selectedFile.id,
        new Blob([bytes], { type: 'application/octet-stream' }),
        etag,
      )
      setEtag(response.headers.etag || etag)
      setSavedContent(content)
      setNotice(`"${selectedFile.originalFilename}" was saved.`)
      await refreshSelectedFile(selectedFile.id)
    } catch (requestError) {
      if (requestError.response?.status === 412) {
        setConflict(true)
        setError('This file was modified elsewhere. Reload the latest version before saving again.')
      } else {
        setError(await getEditorErrorMessage(requestError))
      }
    } finally {
      setBusy(false)
    }
  }

  function openSaveAs() {
    const filename = selectedFile?.originalFilename || 'untitled.txt'
    const dot = filename.lastIndexOf('.')
    const base = dot > 0 ? filename.slice(0, dot) : filename
    const extension = dot > 0 ? filename.slice(dot) : '.txt'
    setSaveAsName(`${base}-copy${extension}`)
    setSaveAsError('')
    setSaveAsOpen(true)
  }

  async function handleSaveAs(event) {
    event.preventDefault()
    const filename = saveAsName.trim()
    const validationError = validateFilename(filename)
    if (validationError) {
      setSaveAsError(validationError)
      return
    }
    if (new TextEncoder().encode(content).length > MAX_EDITABLE_BYTES) {
      setSaveAsError('Text files up to 5 MiB can be saved from the editor.')
      return
    }

    setBusy(true)
    setSaveAsError('')
    setError('')
    setNotice('')
    try {
      const bytes = new TextEncoder().encode(content)
      await saveTextFile(
        filename,
        new Blob([bytes], { type: 'application/octet-stream' }),
      )
      setSaveAsOpen(false)
      setNotice(`A new file named "${filename}" was created.`)
      await loadFiles(false)
    } catch (requestError) {
      setSaveAsError(await getEditorErrorMessage(requestError))
    } finally {
      setBusy(false)
    }
  }

  async function reloadLatest() {
    if (!selectedFile) return
    const file = files.find((item) => item.id === selectedFile.id) || selectedFile
    await openFile(file)
  }

  function handleEditorMount(editor) {
    editorRef.current = editor
    setEditorReady(true)
  }

  function handleLogout() {
    logout()
    navigate('/login', { replace: true })
  }

  const initials = (user?.username || '?').slice(0, 2).toUpperCase()

  return (
    <div className="dashboard-shell">
      <aside className="sidebar">
        <div className="sidebar-brand">
          <Cloud size={22} strokeWidth={1.75} />
          <span>Mini Cloud</span>
        </div>
        <nav aria-label="Primary">
          <NavLink to="/dashboard" end className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <LayoutDashboard size={18} />
            Overview
          </NavLink>
          <NavLink to="/dashboard/file-editor" className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <FileCode2 size={18} />
            File Editor
          </NavLink>
          <NavLink to="/dashboard/image-to-text" className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <ScanText size={18} />
            Image to Text
          </NavLink>
        </nav>
        <p className="sidebar-note">Edit supported text files in your private cloud.</p>
      </aside>

      <div className="dashboard-main">
        <header className="topbar">
          <div>
            <p className="eyebrow">Workspace</p>
            <h1>File Editor</h1>
          </div>
          <div className="topbar-actions">
            <div className="user-chip" title={user?.email}>
              <span className="avatar" aria-hidden="true">{initials}</span>
              <span><strong>{user?.username}</strong><small>{user?.role}</small></span>
            </div>
            <button type="button" className="ghost-button" onClick={handleLogout}>
              <LogOut size={16} />
              Log out
            </button>
          </div>
        </header>

        <main className="dashboard-content file-editor-content">
          <section className="welcome-card file-editor-intro">
            <h2>Edit text files in your private cloud</h2>
            <p>Supported UTF-8 text and programming files. Other formats remain downloadable only.</p>
            <p>ZIP options are available for non-image files of 50 MiB or more. The original stays unchanged.</p>
          </section>

          {(error || notice) && (
            <div className={`alert ${error ? 'alert-error' : 'file-notice'}`} role={error ? 'alert' : 'status'}>
              <Info size={18} />
              <span>{error || notice}</span>
              {conflict && (
                <button type="button" className="secondary-button" onClick={reloadLatest} disabled={busy}>
                  Reload latest
                </button>
              )}
            </div>
          )}

          <section className={`file-editor-layout${selectedFile ? ' has-selection' : ''}`}>
            <div className="welcome-card editor-file-browser">
              <div className="editor-browser-heading">
                <div>
                  <h2>Cloud files</h2>
                  <p>{files.length} file{files.length === 1 ? '' : 's'} available</p>
                </div>
                <button
                  type="button"
                  className="icon-button"
                  title="Refresh files"
                  aria-label="Refresh files"
                  onClick={() => loadFiles()}
                  disabled={loading || busy}
                >
                  <RefreshCw size={17} />
                </button>
              </div>

              <label className="editor-search">
                <Search size={16} />
                <input
                  type="search"
                  value={search}
                  onChange={(event) => setSearch(event.target.value)}
                  placeholder="Search files"
                  aria-label="Search files"
                />
              </label>

              <label className="editor-filter">
                <span>File type</span>
                <select value={filter} onChange={(event) => setFilter(event.target.value)}>
                  <option value="all">All files</option>
                  <option value="text">Editable text</option>
                  <option value="unsupported">Download only</option>
                </select>
              </label>

              {loading ? (
                <p className="file-state">Loading your files…</p>
              ) : visibleFiles.length === 0 ? (
                <div className="file-empty editor-empty">
                  <File size={30} />
                  <h3>{files.length ? 'No matching files' : 'No files yet'}</h3>
                  <p>{files.length ? 'Try another search or file type.' : 'Upload files from Overview to see them here.'}</p>
                </div>
              ) : (
                <div className="editor-file-list">
                  {visibleFiles.map((file) => {
                    const type = getFileType(file)
                    return (
                      <article
                        key={file.id}
                        className={`editor-file-item${selectedFile?.id === file.id ? ' is-selected' : ''}`}
                      >
                        <button type="button" className="editor-file-open" onClick={() => openFile(file)} disabled={busy}>
                          <span className="file-icon"><FileText size={20} /></span>
                          <span className="editor-file-info">
                            <strong title={file.originalFilename}>{file.originalFilename}</strong>
                            <small>{type.label} · {formatBytes(file.fileSize)}</small>
                            <small>Modified {formatDate(file.modifiedAt || file.uploadedAt)}</small>
                          </span>
                        </button>
                        <div className="editor-file-actions">
                          <button
                            type="button"
                            className="icon-button"
                            aria-label={`Open ${file.originalFilename}`}
                            title={type.editable ? 'Open in editor' : 'Show format limitation'}
                            onClick={() => openFile(file)}
                            disabled={busy}
                          >
                            <FileCode2 size={16} />
                          </button>
                          <button
                            type="button"
                            className="icon-button"
                            aria-label={`Download ${file.originalFilename}`}
                            title="Download"
                            onClick={() => handleDownload(file)}
                            disabled={busy}
                          >
                            <Download size={16} />
                          </button>
                          {!isImageFile(file)
                            && !file.compressed
                            && Number(file.fileSize) >= ZIP_OPTIONS_THRESHOLD && (
                            <button
                              type="button"
                              className="icon-button"
                              aria-label={`Create compressed copy of ${file.originalFilename}`}
                              title="Create smaller ZIP copy"
                              onClick={() => openCompressionOptions(file)}
                              disabled={busy}
                            >
                              <Archive size={16} />
                            </button>
                          )}
                        </div>
                      </article>
                    )
                  })}
                </div>
              )}
            </div>

            <section className="welcome-card editor-workspace" aria-label="Text editor workspace">
              {!selectedFile ? (
                <div className="editor-placeholder">
                  <FileCode2 size={36} />
                  <h2>Choose a file to open</h2>
                  <p>Supported UTF-8 text files open here. Other formats can be downloaded.</p>
                </div>
              ) : (
                <>
                  <div className="editor-toolbar">
                    <div className="editor-file-heading">
                      <button type="button" className="icon-button editor-close" onClick={closeEditor} aria-label="Close editor" title="Close editor" disabled={busy}>
                        <X size={17} />
                      </button>
                      <div>
                        <h2 title={selectedFile.originalFilename}>{selectedFile.originalFilename}</h2>
                        <p>{selectedType?.label} · {formatBytes(selectedFile.fileSize)}</p>
                      </div>
                      {isDirty && <span className="editor-dirty-indicator">Unsaved changes</span>}
                    </div>

                    <div className="editor-toolbar-actions">
                      {mode === 'text' && (
                        <>
                          <button type="button" className="icon-button" title="Undo" aria-label="Undo" disabled={!editorReady || busy} onClick={() => editorRef.current?.trigger('toolbar', 'undo')}>
                            <RotateCcw size={16} />
                          </button>
                          <button type="button" className="icon-button" title="Redo" aria-label="Redo" disabled={!editorReady || busy} onClick={() => editorRef.current?.trigger('toolbar', 'redo')}>
                            <RotateCw size={16} />
                          </button>
                          <button type="button" className="icon-button" title="Find in file" aria-label="Find in file" disabled={!editorReady || busy} onClick={() => editorRef.current?.trigger('toolbar', 'actions.find')}>
                            <Search size={16} />
                          </button>
                        </>
                      )}
                      <button type="button" className="ghost-button" onClick={() => handleDownload(selectedFile)} disabled={busy}>
                        <Download size={16} />
                        Download
                      </button>
                      {mode === 'text' && (
                        <>
                          <button type="button" className="secondary-button" onClick={openSaveAs} disabled={busy}>Save As</button>
                          <button type="button" className="primary-button" onClick={handleSave} disabled={busy || !isDirty || !etag}>
                            <Save size={16} />
                            {busy ? 'Saving…' : 'Save'}
                          </button>
                        </>
                      )}
                    </div>
                  </div>

                  <div className="editor-canvas">
                    {busy && mode === 'text' ? (
                      <p className="file-state">Opening file…</p>
                    ) : mode === 'text' ? (
                      <EditorErrorBoundary key={selectedFile.id}>
                        <Suspense fallback={<p className="file-state">Loading Monaco…</p>}>
                          <MonacoEditor
                            height="100%"
                            language={selectedType?.language || 'plaintext'}
                            value={content}
                            onChange={(value) => setContent(value ?? '')}
                            onMount={handleEditorMount}
                            theme="vs-dark"
                            options={{
                              automaticLayout: true,
                              minimap: { enabled: false },
                              fontSize: 14,
                              lineNumbers: 'on',
                              scrollBeyondLastLine: false,
                              wordWrap: 'on',
                            }}
                          />
                        </Suspense>
                      </EditorErrorBoundary>
                    ) : mode === 'unsupported' ? (
                      <div className="editor-placeholder">
                        <Info size={36} />
                        <h2>Text editing is not supported for this file</h2>
                        <p>{selectedType?.label}. This version edits text/code files only; the original is unchanged.</p>
                        <button type="button" className="primary-button" onClick={() => handleDownload(selectedFile)} disabled={busy}>
                          <Download size={16} />
                          Download file
                        </button>
                      </div>
                    ) : (
                      <div className="editor-placeholder">
                        <Info size={36} />
                        <h2>Could not open this text file</h2>
                        <p>Close the workspace or download the original file.</p>
                      </div>
                    )}
                  </div>
                </>
              )}
            </section>
          </section>
        </main>
      </div>

      {saveAsOpen && (
        <div className="save-as-backdrop" role="presentation">
          <section className="save-as-dialog" role="dialog" aria-modal="true" aria-labelledby="save-as-title">
            <div className="save-as-heading">
              <div>
                <h2 id="save-as-title">Save a new cloud file</h2>
                <p>The original file will remain unchanged.</p>
              </div>
              <button type="button" className="icon-button" onClick={() => setSaveAsOpen(false)} aria-label="Close Save As dialog">
                <X size={17} />
              </button>
            </div>
            <form onSubmit={handleSaveAs}>
              <label className="field">
                <span>File name</span>
                <input autoFocus value={saveAsName} onChange={(event) => setSaveAsName(event.target.value)} />
              </label>
              {saveAsError && <p className="save-as-error" role="alert">{saveAsError}</p>}
              <div className="save-as-actions">
                <button type="button" className="secondary-button" onClick={() => setSaveAsOpen(false)} disabled={busy}>Cancel</button>
                <button type="submit" className="primary-button" disabled={busy}>
                  {busy ? 'Saving…' : 'Create file'}
                </button>
              </div>
            </form>
          </section>
        </div>
      )}

      {compressionFile && (
        <div className="save-as-backdrop" role="presentation">
          <section className="save-as-dialog" role="dialog" aria-modal="true" aria-labelledby="compression-title">
            <div className="save-as-heading">
              <div>
                <h2 id="compression-title">ZIP compression options</h2>
                <p>{compressionFile.originalFilename} · {formatBytes(compressionFile.fileSize)}</p>
              </div>
              <button
                type="button"
                className="icon-button"
                onClick={() => setCompressionFile(null)}
                aria-label="Close ZIP options"
                disabled={busy}
              >
                <X size={17} />
              </button>
            </div>
            <label className="field">
              <span>Compression</span>
              <select
                value={compressionLevel}
                onChange={(event) => setCompressionLevel(Number(event.target.value))}
                disabled={busy}
              >
                <option value={1}>Fast</option>
                <option value={6}>Balanced</option>
                <option value={9}>Smallest ZIP</option>
              </select>
            </label>
            <div className="save-as-actions">
              <button
                type="button"
                className="secondary-button"
                onClick={() => setCompressionFile(null)}
                disabled={busy}
              >
                Cancel
              </button>
              <button
                type="button"
                className="primary-button"
                onClick={handleCompress}
                disabled={busy}
              >
                <Archive size={16} />
                {busy ? 'Compressing…' : 'Create ZIP copy'}
              </button>
            </div>
          </section>
        </div>
      )}
    </div>
  )
}
