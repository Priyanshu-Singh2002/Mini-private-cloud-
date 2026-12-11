import { useEffect, useRef, useState } from 'react'
import {
  Check,
  Cloud,
  Copy,
  Download,
  FileCode2,
  Image,
  Info,
  LayoutDashboard,
  LoaderCircle,
  LogOut,
  ScanText,
  Upload,
  X,
} from 'lucide-react'
import { NavLink, useNavigate } from 'react-router-dom'
import { createWorker, PSM } from 'tesseract.js'
import { uploadFile } from '../api/files'
import { getApiErrorMessage } from '../api/errors'
import { useAuth } from '../hooks/useAuth'

const MAX_IMAGE_SIZE_BYTES = 10 * 1024 * 1024
const OCR_LANGUAGE = 'eng'
const ACCEPTED_IMAGE_TYPES = new Set([
  'image/jpeg',
  'image/png',
  'image/webp',
  'image/bmp',
  'image/gif',
])

function formatBytes(bytes) {
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function getImageError(file) {
  if (!ACCEPTED_IMAGE_TYPES.has(file.type)) {
    return 'Choose a JPEG, PNG, WebP, BMP, or GIF image.'
  }

  if (file.size > MAX_IMAGE_SIZE_BYTES) {
    return `Choose an image no larger than ${formatBytes(MAX_IMAGE_SIZE_BYTES)}.`
  }

  return ''
}

function getProgressLabel(status) {
  if (status.includes('language') || status.includes('traineddata')) {
    return 'Loading English language data…'
  }

  if (status.includes('core') || status.includes('api') || status.includes('worker')) {
    return 'Preparing OCR engine…'
  }

  if (status.includes('recogniz')) {
    return 'Reading text from the image…'
  }

  return 'Preparing image…'
}

function getUploadErrorMessage(error) {
  const status = error?.response?.status

  if (status === 401) {
    return 'Your session has expired. Sign in again, then retry saving the text.'
  }

  if (status === 413) {
    return 'Storage quota exceeded. Free up space or ask your administrator about your quota.'
  }

  if (status >= 500) {
    return 'The cloud service could not save this text file. Please try again; if the problem continues, contact your administrator.'
  }

  return getApiErrorMessage(error)
}

function getOtsuThreshold(histogram, pixelCount) {
  const totalIntensity = histogram.reduce(
    (total, count, intensity) => total + count * intensity,
    0,
  )
  let backgroundWeight = 0
  let backgroundIntensity = 0
  let bestVariance = -1
  let threshold = 127

  for (let intensity = 0; intensity < histogram.length; intensity += 1) {
    backgroundWeight += histogram[intensity]
    if (backgroundWeight === 0) continue

    const foregroundWeight = pixelCount - backgroundWeight
    if (foregroundWeight === 0) break

    backgroundIntensity += intensity * histogram[intensity]
    const backgroundMean = backgroundIntensity / backgroundWeight
    const foregroundMean =
      (totalIntensity - backgroundIntensity) / foregroundWeight
    const variance = backgroundWeight
      * foregroundWeight
      * (backgroundMean - foregroundMean) ** 2

    if (variance > bestVariance) {
      bestVariance = variance
      threshold = intensity
    }
  }

  return threshold
}

async function prepareImageForOcr(file) {
  const bitmap = await createImageBitmap(file)

  try {
    const scale = Math.min(3, 2200 / Math.max(bitmap.width, bitmap.height))
    const width = Math.max(1, Math.round(bitmap.width * scale))
    const height = Math.max(1, Math.round(bitmap.height * scale))
    const canvas = document.createElement('canvas')
    canvas.width = width
    canvas.height = height

    const context = canvas.getContext('2d', { willReadFrequently: true })
    if (!context) {
      throw new Error('Image processing is unavailable in this browser.')
    }

    context.imageSmoothingEnabled = true
    context.imageSmoothingQuality = 'high'
    context.fillStyle = '#fff'
    context.fillRect(0, 0, width, height)
    context.filter = 'grayscale(1) contrast(1.15)'
    context.drawImage(bitmap, 0, 0, width, height)

    const imageData = context.getImageData(0, 0, width, height)
    const grayscale = new Uint8Array(width * height)
    const histogram = new Uint32Array(256)

    for (let start = 0; start < grayscale.length; start += 200_000) {
      const end = Math.min(start + 200_000, grayscale.length)
      for (let pixel = start; pixel < end; pixel += 1) {
        const offset = pixel * 4
        const value = Math.round(
          imageData.data[offset] * 0.299
            + imageData.data[offset + 1] * 0.587
            + imageData.data[offset + 2] * 0.114,
        )
        grayscale[pixel] = value
        histogram[value] += 1
      }

      if (end < grayscale.length) {
        await new Promise((resolve) => window.setTimeout(resolve, 0))
      }
    }

    const threshold = getOtsuThreshold(histogram, grayscale.length)

    for (let start = 0; start < grayscale.length; start += 200_000) {
      const end = Math.min(start + 200_000, grayscale.length)
      for (let pixel = start; pixel < end; pixel += 1) {
        const offset = pixel * 4
        const value = grayscale[pixel] <= threshold ? 0 : 255
        imageData.data[offset] = value
        imageData.data[offset + 1] = value
        imageData.data[offset + 2] = value
        imageData.data[offset + 3] = 255
      }

      if (end < grayscale.length) {
        await new Promise((resolve) => window.setTimeout(resolve, 0))
      }
    }

    context.putImageData(imageData, 0, 0)
    return canvas
  } finally {
    bitmap.close()
  }
}

export default function OcrPage() {
  const { user, logout } = useAuth()
  const navigate = useNavigate()
  const inputRef = useRef(null)
  const workerRef = useRef(null)
  const previewUrlRef = useRef('')
  const mountedRef = useRef(true)
  const [selectedImage, setSelectedImage] = useState(null)
  const [previewUrl, setPreviewUrl] = useState('')
  const [extractedText, setExtractedText] = useState('')
  const [progress, setProgress] = useState(0)
  const [progressLabel, setProgressLabel] = useState('')
  const [extracting, setExtracting] = useState(false)
  const [saving, setSaving] = useState(false)
  const [dragging, setDragging] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [emptyResult, setEmptyResult] = useState(false)

  useEffect(() => {
    mountedRef.current = true

    return () => {
      mountedRef.current = false
      const worker = workerRef.current
      workerRef.current = null
      if (worker) {
        worker.terminate().catch((terminationError) => {
          console.error('Could not terminate the OCR worker:', terminationError)
        })
      }

      if (previewUrlRef.current) {
        URL.revokeObjectURL(previewUrlRef.current)
        previewUrlRef.current = ''
      }
    }
  }, [])

  function chooseImage(file) {
    if (!file) return

    setError('')
    setNotice('')
    setExtractedText('')
    setEmptyResult(false)
    setProgress(0)
    setProgressLabel('')

    const validationError = getImageError(file)
    if (validationError) {
      setSelectedImage(null)
      setPreviewUrl('')
      if (previewUrlRef.current) {
        URL.revokeObjectURL(previewUrlRef.current)
        previewUrlRef.current = ''
      }
      setError(validationError)
      return
    }

    if (previewUrlRef.current) {
      URL.revokeObjectURL(previewUrlRef.current)
    }

    const nextPreviewUrl = URL.createObjectURL(file)
    previewUrlRef.current = nextPreviewUrl
    setSelectedImage(file)
    setPreviewUrl(nextPreviewUrl)
  }

  function handleImageChange(event) {
    chooseImage(event.target.files?.[0])
    event.target.value = ''
  }

  function handleDrop(event) {
    event.preventDefault()
    setDragging(false)
    if (!extracting && !saving) {
      chooseImage(event.dataTransfer.files?.[0])
    }
  }

  async function handleExtract() {
    if (!selectedImage) {
      setError('Choose an image before extracting text.')
      return
    }

    setError('')
    setNotice('')
    setExtractedText('')
    setEmptyResult(false)
    setProgress(0)
    setProgressLabel('Enhancing image for OCR…')
    setExtracting(true)
    let worker
    let stage = 'image'

    try {
      const preparedImage = await prepareImageForOcr(selectedImage)
      if (!mountedRef.current) return

      stage = 'engine'
      worker = await createWorker(OCR_LANGUAGE, 1, {
        logger: (message) => {
          if (!mountedRef.current) return
          if (Number.isFinite(message.progress)) {
            setProgress(Math.max(0, Math.min(100, Math.round(message.progress * 100))))
          }
          if (message.status) {
            setProgressLabel(getProgressLabel(message.status.toLowerCase()))
          }
        },
      })
      workerRef.current = worker
      if (!mountedRef.current) {
        workerRef.current = null
        await worker.terminate()
        return
      }

      stage = 'recognition'
      await worker.setParameters({
        tessedit_pageseg_mode: PSM.SINGLE_BLOCK,
        preserve_interword_spaces: '1',
        user_defined_dpi: '300',
      })
      const { data } = await worker.recognize(preparedImage)
      const result = data.text.trim()
      if (!mountedRef.current) return

      setExtractedText(result)
      setEmptyResult(!result)
      setProgress(100)
      setProgressLabel('Extraction complete')
      setNotice(result ? 'Text extracted. You can edit it below.' : '')
    } catch {
      if (mountedRef.current) {
        const errorMessage = stage === 'image'
          ? 'Could not prepare this image for OCR. Try another supported image.'
          : stage === 'engine'
            ? 'Could not load the OCR engine or English language data. Check your connection and try again.'
            : 'Text extraction failed. Try another image or a clearer version.'
        setError(errorMessage)
      }
    } finally {
      if (worker && workerRef.current === worker) {
        workerRef.current = null
        try {
          await worker.terminate()
        } catch (terminationError) {
          console.error('Could not terminate the OCR worker:', terminationError)
        }
      }
      if (mountedRef.current) {
        setExtracting(false)
      }
    }
  }

  async function handleCopy() {
    try {
      await navigator.clipboard.writeText(extractedText)
      setError('')
      setNotice('Text copied to the clipboard.')
    } catch {
      setError('Clipboard access was denied. Select and copy the text manually.')
      setNotice('')
    }
  }

  function handleDownload() {
    let objectUrl
    try {
      const blob = new Blob([extractedText], { type: 'text/plain;charset=utf-8' })
      objectUrl = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = objectUrl
      link.download = `${selectedImage?.name.replace(/\.[^.]+$/, '') || 'image'}-text.txt`
      document.body.appendChild(link)
      link.click()
      link.remove()
      window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000)
      setError('')
      setNotice('Text file download started.')
    } catch {
      if (objectUrl) URL.revokeObjectURL(objectUrl)
      setError('The text file could not be downloaded. Try again.')
      setNotice('')
    }
  }

  async function handleSave() {
    if (!extractedText.trim()) return

    setSaving(true)
    setError('')
    setNotice('')
    try {
      const filename = `${selectedImage?.name.replace(/\.[^.]+$/, '') || 'image'}-text.txt`
      const textFile = new File([extractedText], filename, {
        type: 'text/plain;charset=utf-8',
      })
      await uploadFile(textFile)
      if (mountedRef.current) {
        setNotice(`"${filename}" was saved to your private cloud.`)
      }
    } catch (uploadError) {
      if (mountedRef.current) setError(getUploadErrorMessage(uploadError))
    } finally {
      if (mountedRef.current) setSaving(false)
    }
  }

  function handleReset() {
    if (previewUrlRef.current) {
      URL.revokeObjectURL(previewUrlRef.current)
      previewUrlRef.current = ''
    }
    setSelectedImage(null)
    setPreviewUrl('')
    setExtractedText('')
    setProgress(0)
    setProgressLabel('')
    setEmptyResult(false)
    setError('')
    setNotice('')
    if (inputRef.current) inputRef.current.value = ''
  }

  function handleLogout() {
    logout()
    navigate('/login', { replace: true })
  }

  const initials = (user?.username || '?').slice(0, 2).toUpperCase()
  const hasText = Boolean(extractedText.trim())
  const busy = extracting || saving

  return (
    <div className="dashboard-shell">
      <aside className="sidebar">
        <div className="sidebar-brand">
          <Cloud size={22} strokeWidth={1.75} />
          <span>Mini Cloud</span>
        </div>

        <nav aria-label="Primary">
          <NavLink
            to="/dashboard"
            end
            className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}
          >
            <LayoutDashboard size={18} />
            Overview
          </NavLink>
          <NavLink
            to="/dashboard/file-editor"
            className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}
          >
            <FileCode2 size={18} />
            File Editor
          </NavLink>
          <NavLink
            to="/dashboard/image-to-text"
            className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}
          >
            <ScanText size={18} />
            Image to Text
          </NavLink>
        </nav>

        <p className="sidebar-note">
          Your private workspace for uploading, managing, and downloading files.
        </p>
      </aside>

      <div className="dashboard-main">
        <header className="topbar">
          <div>
            <p className="eyebrow">Workspace</p>
            <h1>Image to Text</h1>
          </div>
          <div className="topbar-actions">
            <div className="user-chip" title={user?.email}>
              <span className="avatar" aria-hidden="true">{initials}</span>
              <span>
                <strong>{user?.username}</strong>
                <small>{user?.role}</small>
              </span>
            </div>
            <button type="button" className="ghost-button" onClick={handleLogout}>
              <LogOut size={16} />
              Log out
            </button>
          </div>
        </header>

        <main className="dashboard-content">
          <section className="welcome-card ocr-intro">
            <h2>Extract text from an image</h2>
            <p>
              OCR runs locally in your browser. Your image is never uploaded;
              only a text file is sent to your private cloud if you choose to save it.
              Clear, high-contrast images work best; handwriting may need correction.
            </p>
          </section>

          {(error || notice) && (
            <div
              className={`ocr-feedback${error ? ' is-error' : ''}`}
              role={error ? 'alert' : 'status'}
            >
              {error ? <Info size={18} /> : <Check size={18} />}
              <span>{error || notice}</span>
              {error && (
                <button
                  type="button"
                  className="icon-button"
                  aria-label="Dismiss message"
                  onClick={() => setError('')}
                >
                  <X size={16} />
                </button>
              )}
            </div>
          )}

          <section className="welcome-card ocr-workspace">
            <div
              className={`ocr-dropzone${dragging ? ' is-dragging' : ''}${selectedImage ? ' has-image' : ''}`}
              onDragEnter={(event) => {
                event.preventDefault()
                setDragging(true)
              }}
              onDragOver={(event) => event.preventDefault()}
              onDragLeave={(event) => {
                if (!event.currentTarget.contains(event.relatedTarget)) setDragging(false)
              }}
              onDrop={handleDrop}
            >
              <input
                ref={inputRef}
                type="file"
                accept="image/jpeg,image/png,image/webp,image/bmp,image/gif"
                onChange={handleImageChange}
                disabled={busy}
                hidden
              />
              {previewUrl ? (
                <img className="ocr-image-preview" src={previewUrl} alt="Selected image preview" />
              ) : (
                <div className="ocr-upload-prompt">
                  <span className="ocr-upload-icon"><Image size={26} /></span>
                  <h3>Choose an image to get started</h3>
                  <p>Drag and drop an image here, or browse your device.</p>
                  <small>JPEG, PNG, WebP, BMP, or GIF · Up to 10 MB</small>
                </div>
              )}
              <div className="ocr-image-actions">
                <button
                  type="button"
                  className="ghost-button"
                  onClick={() => inputRef.current?.click()}
                  disabled={busy}
                >
                  <Upload size={16} />
                  {selectedImage ? 'Choose another image' : 'Browse Image'}
                </button>
                {selectedImage && (
                  <span className="ocr-selected-name" title={selectedImage.name}>
                    {selectedImage.name} · {formatBytes(selectedImage.size)}
                  </span>
                )}
              </div>
            </div>

            <div className="ocr-primary-actions">
              <button
                type="button"
                className="primary-button ocr-extract-button"
                onClick={handleExtract}
                disabled={!selectedImage || busy}
              >
                {extracting ? <LoaderCircle className="spin" size={17} /> : <ScanText size={17} />}
                {extracting ? 'Extracting…' : 'Extract Text'}
              </button>
              <button
                type="button"
                className="ghost-button"
                onClick={handleReset}
                disabled={busy || (!selectedImage && !extractedText && !error && !notice)}
              >
                Clear / Reset
              </button>
            </div>

            {extracting && (
              <div className="ocr-progress" aria-live="polite">
                <div className="ocr-progress-label">
                  <span>{progressLabel || 'Preparing OCR…'}</span>
                  <span>{progress}%</span>
                </div>
                <div
                  className="usage-bar"
                  role="progressbar"
                  aria-label="OCR progress"
                  aria-valuemin={0}
                  aria-valuemax={100}
                  aria-valuenow={progress}
                >
                  <div className="usage-bar-fill" style={{ width: `${progress}%` }} />
                </div>
                <small>The first run may download English OCR data to your browser.</small>
              </div>
            )}
          </section>

          <section className="welcome-card ocr-result">
            <div className="file-section-heading">
              <div>
                <h2>Extracted text</h2>
                <p>Edit the result before copying, downloading, or saving it.</p>
              </div>
              <div className="file-actions">
                <button
                  type="button"
                  className="ghost-button"
                  onClick={handleCopy}
                  disabled={!hasText || busy}
                >
                  <Copy size={16} />
                  Copy Text
                </button>
                <button
                  type="button"
                  className="ghost-button"
                  onClick={handleDownload}
                  disabled={!hasText || busy}
                >
                  <Download size={16} />
                  Download TXT
                </button>
                <button
                  type="button"
                  className="primary-button ocr-save-button"
                  onClick={handleSave}
                  disabled={!hasText || busy}
                >
                  <Cloud size={16} />
                  {saving ? 'Saving…' : 'Save to Cloud'}
                </button>
              </div>
            </div>

            <label className="ocr-text-label" htmlFor="ocr-result-text">
              OCR result
            </label>
            <textarea
              id="ocr-result-text"
              className="ocr-textarea"
              value={extractedText}
              onChange={(event) => setExtractedText(event.target.value)}
              placeholder="Your extracted text will appear here. You can also type or edit text in this area."
              disabled={extracting}
            />
            {emptyResult && (
              <p className="field-hint">
                No text was detected. Try a sharper image with higher contrast.
              </p>
            )}
          </section>
        </main>
      </div>
    </div>
  )
}
