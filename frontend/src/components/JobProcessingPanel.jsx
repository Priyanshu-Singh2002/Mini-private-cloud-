import { useCallback, useEffect, useMemo, useState } from 'react'
import { ArrowDown, ArrowUp, Cpu, Info, RefreshCw, X } from 'lucide-react'
import { cancelJob, getMyJobs, submitJob } from '../api/jobs'
import { downloadFile, saveTextFile } from '../api/files'
import { getApiErrorMessage } from '../api/errors'

const JOB_OPTIONS = [
  ['TEXT_STATS', 'Text word and line count'],
  ['CSV_STATS', 'CSV row statistics'],
  ['BATCH_SUM', 'Bounded batch sum'],
  ['NOTES_SUMMARIZER', 'Notes summarizer'],
  ['FLASHCARD_GENERATOR', 'Flashcard generator'],
  ['STUDENT_EXPENSE_ANALYZER', 'Student expense analyzer'],
  ['IMAGE_TO_PDF', 'Image to PDF'],
  ['DOCUMENT_MERGER', 'Document merger'],
]

const JOB_DESCRIPTIONS = {
  TEXT_STATS: 'Count words, lines, and characters in an uploaded file.',
  CSV_STATS: 'Count rows, columns, and empty cells in an uploaded CSV.',
  BATCH_SUM: 'Add a bounded list of numbers using the existing batch job.',
  NOTES_SUMMARIZER: 'Extract a concise summary, important points, and keywords from TXT, MD, DOC, DOCX, or text-based PDF.',
  FLASHCARD_GENERATOR: 'Create rule-based question-and-answer cards from TXT, MD, DOC, DOCX, or text-based PDF.',
  STUDENT_EXPENSE_ANALYZER: 'Analyze a CSV with Date, Category, Description, and Amount columns.',
  IMAGE_TO_PDF: 'Convert ordered JPG, JPEG, or PNG files to A4 portrait or landscape PDF.',
  DOCUMENT_MERGER: 'Merge at least two of your private-cloud PDF files in the chosen order.',
}

const FILE_EXTENSIONS = {
  NOTES_SUMMARIZER: ['txt', 'md', 'pdf', 'doc', 'docx'],
  FLASHCARD_GENERATOR: ['txt', 'md', 'pdf', 'doc', 'docx'],
  STUDENT_EXPENSE_ANALYZER: ['csv'],
  IMAGE_TO_PDF: ['jpg', 'jpeg', 'png'],
  DOCUMENT_MERGER: ['pdf'],
}

function extension(filename) {
  const index = String(filename || '').lastIndexOf('.')
  return index < 0 ? '' : filename.slice(index + 1).toLowerCase()
}

function parseResult(job) {
  try {
    return JSON.parse(job.result || '{}')
  } catch {
    return null
  }
}

function csvCell(value) {
  const text = String(value ?? '')
  return `"${text.replaceAll('"', '""')}"`
}

function expenseCsv(result) {
  const rows = [
    ['Metric', 'Value'],
    ['Total expenses', result.totalExpenses],
    ['Daily average', result.dailyAverage],
    ['Daily average basis', result.dailyAverageBasis],
    ['Highest spending category', result.highestSpendingCategory],
    ['Highest spending amount', result.highestSpendingAmount],
    ...Object.entries(result.categoryExpenses || {}).map(
      ([category, amount]) => [`Category: ${category}`, amount],
    ),
    ...Object.entries(result.monthlyTotals || {}).map(
      ([month, amount]) => [`Month: ${month}`, amount],
    ),
  ]
  return rows.map((row) => row.map(csvCell).join(',')).join('\r\n')
}

function numberValue(value) {
  const result = Number(value)
  return Number.isFinite(result) ? result : 0
}

export default function JobProcessingPanel({ files, onFilesChanged }) {
  const [jobs, setJobs] = useState([])
  const [jobsLoading, setJobsLoading] = useState(true)
  const [jobType, setJobType] = useState('TEXT_STATS')
  const [jobPriority, setJobPriority] = useState('MEDIUM')
  const [jobFileId, setJobFileId] = useState('')
  const [jobFileIds, setJobFileIds] = useState([])
  const [candidateFileId, setCandidateFileId] = useState('')
  const [jobValues, setJobValues] = useState('1, 2, 3, 4, 5')
  const [orientation, setOrientation] = useState('PORTRAIT')
  const [submittingJob, setSubmittingJob] = useState(false)
  const [busyJobId, setBusyJobId] = useState(null)
  const [savingJobId, setSavingJobId] = useState(null)
  const [jobError, setJobError] = useState('')
  const [jobNotice, setJobNotice] = useState('')
  const [preview, setPreview] = useState(null)

  const loadJobs = useCallback(async (showLoading = true) => {
    if (showLoading) setJobsLoading(true)
    try {
      const { data } = await getMyJobs()
      const loadedJobs = Array.isArray(data) ? data : []
      setJobs(loadedJobs)
      const hasGeneratedPdf = loadedJobs.some((job) => {
        if (
          job.status !== 'COMPLETED'
          || !['IMAGE_TO_PDF', 'DOCUMENT_MERGER'].includes(job.jobType)
        ) {
          return false
        }
        return Boolean(parseResult(job)?.outputFileId)
      })
      if (hasGeneratedPdf) await onFilesChanged()
    } catch (error) {
      setJobError(getApiErrorMessage(error))
    } finally {
      if (showLoading) setJobsLoading(false)
    }
  }, [onFilesChanged])

  useEffect(() => {
    let active = true
    getMyJobs()
      .then(({ data }) => {
        if (active) setJobs(Array.isArray(data) ? data : [])
      })
      .catch((error) => {
        if (active) setJobError(getApiErrorMessage(error))
      })
      .finally(() => {
        if (active) setJobsLoading(false)
      })

    return () => {
      active = false
    }
  }, [])

  useEffect(() => () => {
    if (preview?.url) URL.revokeObjectURL(preview.url)
  }, [preview])

  const eligibleFiles = useMemo(() => {
    const extensions = FILE_EXTENSIONS[jobType]
    if (!extensions) return files
    return files.filter((file) => extensions.includes(extension(file.originalFilename)))
  }, [files, jobType])

  const isMultiFileJob = jobType === 'IMAGE_TO_PDF' || jobType === 'DOCUMENT_MERGER'

  function changeJobType(value) {
    setJobType(value)
    setJobFileId('')
    setJobFileIds([])
    setCandidateFileId('')
  }

  function addSelectedFile() {
    if (!candidateFileId) return
    if (jobFileIds.includes(candidateFileId)) {
      setJobError('That file is already in the selection.')
      return
    }
    setJobFileIds((current) => [...current, candidateFileId])
    setCandidateFileId('')
    setJobError('')
  }

  function moveSelectedFile(index, direction) {
    const destination = index + direction
    if (destination < 0 || destination >= jobFileIds.length) return
    setJobFileIds((current) => {
      const next = [...current]
      ;[next[index], next[destination]] = [next[destination], next[index]]
      return next
    })
  }

  function removeSelectedFile(fileId) {
    setJobFileIds((current) => current.filter((id) => id !== fileId))
  }

  async function handleSubmitJob(event) {
    event.preventDefault()
    setJobError('')
    setJobNotice('')
    setSubmittingJob(true)

    try {
      const payload = {
        jobType,
        priority: jobPriority,
      }

      if (jobType === 'BATCH_SUM') {
        const values = jobValues
          .split(/[\s,]+/)
          .map((item) => item.trim())
          .filter(Boolean)
          .map(Number)

        if (values.length === 0 || values.some((value) => !Number.isFinite(value))) {
          setJobError('Enter a bounded list of numbers, separated by commas.')
          return
        }
        payload.values = values
      } else if (isMultiFileJob) {
        const minimumCount = jobType === 'DOCUMENT_MERGER' ? 2 : 1
        if (jobFileIds.length < minimumCount) {
          setJobError(
            minimumCount === 2
              ? 'Select at least two PDFs to merge.'
              : 'Select at least one image.',
          )
          return
        }
        payload.fileIds = jobFileIds.map(Number)
        if (jobType === 'IMAGE_TO_PDF') {
          payload.pageSize = 'A4'
          payload.orientation = orientation
        }
      } else {
        if (!jobFileId) {
          setJobError('Select one of your private-cloud files as job input.')
          return
        }
        payload.fileId = Number(jobFileId)
      }

      const { data } = await submitJob(payload)
      setJobNotice(`Job ${data.id} queued as ${data.status}.`)
      await loadJobs(false)
    } catch (error) {
      setJobError(getApiErrorMessage(error))
    } finally {
      setSubmittingJob(false)
    }
  }

  async function handleCancelJob(job) {
    setBusyJobId(job.id)
    setJobError('')
    setJobNotice('')
    try {
      await cancelJob(job.id)
      setJobNotice(`Job ${job.id} was cancelled.`)
      await loadJobs(false)
    } catch (error) {
      setJobError(getApiErrorMessage(error))
    } finally {
      setBusyJobId(null)
    }
  }

  async function saveTextResult(job, filename, content) {
    setSavingJobId(job.id)
    setJobError('')
    setJobNotice('')
    try {
      const { data } = await saveTextFile(filename, content)
      setJobNotice(`Saved "${data.originalFilename}" to your private cloud.`)
      await onFilesChanged()
    } catch (error) {
      setJobError(getApiErrorMessage(error))
    } finally {
      setSavingJobId(null)
    }
  }

  async function showPdfPreview(job, result) {
    setJobError('')
    try {
      const { data } = await downloadFile(result.outputFileId)
      const url = URL.createObjectURL(data)
      setPreview({ jobId: job.id, url })
    } catch (error) {
      setJobError(getApiErrorMessage(error))
    }
  }

  async function downloadPdf(job, result) {
    setJobError('')
    try {
      const { data } = await downloadFile(result.outputFileId)
      const url = URL.createObjectURL(data)
      const link = document.createElement('a')
      link.href = url
      link.download = result.outputFilename || `job-${job.id}.pdf`
      document.body.appendChild(link)
      link.click()
      link.remove()
      URL.revokeObjectURL(url)
    } catch (error) {
      setJobError(getApiErrorMessage(error))
    }
  }

  function renderExpenseResult(job, result) {
    const categories = Object.entries(result.categoryExpenses || {})
      .sort((left, right) => numberValue(right[1]) - numberValue(left[1]))
    const maximum = Math.max(1, ...categories.map(([, amount]) => numberValue(amount)))

    return (
      <div className="job-result-panel">
        <p><strong>Total:</strong> {result.totalExpenses}</p>
        <p>
          <strong>Daily average:</strong> {result.dailyAverage}
          <span className="field-hint"> ({result.dailyAverageBasis})</span>
        </p>
        <p>
          <strong>Highest category:</strong> {result.highestSpendingCategory}
          {' '}({result.highestSpendingAmount})
        </p>
        <p>
          {result.validRecordCount} valid records; {result.invalidRecordCount} invalid records.
        </p>

        <h4>Expenses by category</h4>
        <div className="job-chart-list">
          {categories.map(([category, amount]) => (
            <div className="job-chart-row" key={category}>
              <span>{category}</span>
              <div className="job-chart-track" aria-label={`${category}: ${amount}`}>
                <span style={{ width: `${(numberValue(amount) / maximum) * 100}%` }} />
              </div>
              <strong>{amount}</strong>
            </div>
          ))}
        </div>

        <h4>Monthly totals</h4>
        <div className="job-result-table-wrap">
          <table className="job-result-table">
            <thead><tr><th>Month</th><th>Total</th></tr></thead>
            <tbody>
              {Object.entries(result.monthlyTotals || {}).map(([month, amount]) => (
                <tr key={month}><td>{month}</td><td>{amount}</td></tr>
              ))}
            </tbody>
          </table>
        </div>

        {result.invalidRecords?.length > 0 && (
          <>
            <h4>Skipped rows</h4>
            <ul className="job-errors-list">
              {result.invalidRecords.map((record) => (
                <li key={`${record.row}-${record.message}`}>
                  Row {record.row}: {record.message}
                </li>
              ))}
            </ul>
          </>
        )}
        {result.invalidRecordCount > result.invalidRecords?.length && (
          <p className="field-hint">
            Showing the first {result.invalidRecords.length} row errors.
          </p>
        )}
        <button
          type="button"
          className="ghost-button job-result-action"
          disabled={savingJobId === job.id}
          onClick={() => saveTextResult(
            job,
            `expense-analysis-${job.id}.csv`,
            expenseCsv(result),
          )}
        >
          {savingJobId === job.id ? 'Saving…' : 'Save report as CSV'}
        </button>
      </div>
    )
  }

  function renderResult(job) {
    if (job.status === 'FAILED') return job.errorMessage || 'Job failed.'
    if (job.status !== 'COMPLETED') return '—'
    const result = parseResult(job)
    if (!result) return <pre className="job-result">{job.result}</pre>

    if (job.jobType === 'NOTES_SUMMARIZER') {
      const text = [
        'Summary',
        result.summary,
        '',
        'Important points',
        ...(result.importantPoints || []).map((point) => `- ${point}`),
        '',
        `Keywords: ${(result.keywords || []).join(', ')}`,
      ].join('\n')
      return (
        <div className="job-result-panel">
          <p>{result.summary}</p>
          <h4>Important points</h4>
          <ul>{(result.importantPoints || []).map((point) => <li key={point}>{point}</li>)}</ul>
          <p><strong>Keywords:</strong> {(result.keywords || []).join(', ')}</p>
          <button
            type="button"
            className="ghost-button job-result-action"
            disabled={savingJobId === job.id}
            onClick={() => saveTextResult(job, `notes-summary-${job.id}.txt`, text)}
          >
            {savingJobId === job.id ? 'Saving…' : 'Save summary as TXT'}
          </button>
        </div>
      )
    }

    if (job.jobType === 'FLASHCARD_GENERATOR') {
      const cards = result.cards || []
      const text = cards.map((card, index) =>
        `${index + 1}. Q: ${card.question}\n   A: ${card.answer}`,
      ).join('\n\n')
      const csv = [
        ['Question', 'Answer'].map(csvCell).join(','),
        ...cards.map((card) =>
          [card.question, card.answer].map(csvCell).join(','),
        ),
      ].join('\r\n')
      return (
        <div className="job-result-panel">
          <div className="job-result-table-wrap">
            <table className="job-result-table">
              <thead><tr><th>Question</th><th>Answer</th></tr></thead>
              <tbody>
                {cards.map((card, index) => (
                  <tr key={`${index}-${card.question}`}>
                    <td>{card.question}</td><td>{card.answer}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <div className="job-result-actions">
            <button
              type="button"
              className="ghost-button"
              disabled={savingJobId === job.id}
              onClick={() => saveTextResult(job, `flashcards-${job.id}.csv`, csv)}
            >
              Save as CSV
            </button>
            <button
              type="button"
              className="ghost-button"
              disabled={savingJobId === job.id}
              onClick={() => saveTextResult(job, `flashcards-${job.id}.txt`, text)}
            >
              Save as TXT
            </button>
          </div>
        </div>
      )
    }

    if (job.jobType === 'STUDENT_EXPENSE_ANALYZER') {
      return renderExpenseResult(job, result)
    }

    if (job.jobType === 'IMAGE_TO_PDF' || job.jobType === 'DOCUMENT_MERGER') {
      return (
        <div className="job-result-panel">
          <p>
            <strong>{result.pageCount}</strong> pages · Saved to private cloud as{' '}
            <strong>{result.outputFilename}</strong> (file {result.outputFileId}).
          </p>
          <div className="job-result-actions">
            <button
              type="button"
              className="ghost-button"
              onClick={() => showPdfPreview(job, result)}
            >
              Preview PDF
            </button>
            <button
              type="button"
              className="ghost-button"
              onClick={() => downloadPdf(job, result)}
            >
              Download PDF
            </button>
          </div>
          {preview?.jobId === job.id && (
            <div className="job-pdf-preview">
              <button
                type="button"
                className="ghost-button"
                onClick={() => setPreview(null)}
              >
                <X size={15} /> Close preview
              </button>
              <iframe title={`PDF preview for job ${job.id}`} src={preview.url} />
            </div>
          )}
        </div>
      )
    }

    return <pre className="job-result">{job.result}</pre>
  }

  return (
    <section className="welcome-card">
      <div className="file-section-heading">
        <div>
          <h2>Job processing</h2>
          <p>
            Submit a predefined task. Jobs run in the existing priority queue
            in the background.
          </p>
        </div>
        <button
          type="button"
          className="ghost-button"
          onClick={() => loadJobs()}
          disabled={jobsLoading || submittingJob}
        >
          <RefreshCw size={16} />
          Refresh jobs
        </button>
      </div>

      {jobError && (
        <div className="alert alert-error" role="alert">
          <Info size={18} />
          <span>{jobError}</span>
        </div>
      )}
      {jobNotice && <div className="file-notice" role="status">{jobNotice}</div>}

      <form className="job-form" onSubmit={handleSubmitJob}>
        <div className="job-form-grid">
          <div className="field">
            <label htmlFor="jobType">Job type</label>
            <select
              id="jobType"
              value={jobType}
              onChange={(event) => changeJobType(event.target.value)}
            >
              {JOB_OPTIONS.map(([value, label]) => (
                <option key={value} value={value}>{label}</option>
              ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="jobPriority">Priority</label>
            <select
              id="jobPriority"
              value={jobPriority}
              onChange={(event) => setJobPriority(event.target.value)}
            >
              <option value="HIGH">HIGH</option>
              <option value="MEDIUM">MEDIUM</option>
              <option value="LOW">LOW</option>
            </select>
          </div>
        </div>

        <p className="field-hint">{JOB_DESCRIPTIONS[jobType]}</p>

        {jobType === 'BATCH_SUM' ? (
          <div className="field">
            <label htmlFor="jobValues">Numbers to sum</label>
            <textarea
              id="jobValues"
              value={jobValues}
              onChange={(event) => setJobValues(event.target.value)}
              placeholder="1, 2, 3, 4"
            />
            <p className="field-hint">Comma-separated numbers. The backend limits list size.</p>
          </div>
        ) : isMultiFileJob ? (
          <>
            <div className="field job-file-picker">
              <label htmlFor="jobCandidateFile">Add a private-cloud file</label>
              <div className="job-file-picker-controls">
                <select
                  id="jobCandidateFile"
                  value={candidateFileId}
                  onChange={(event) => setCandidateFileId(event.target.value)}
                >
                  <option value="">Select a file</option>
                  {eligibleFiles
                    .filter((file) => !jobFileIds.includes(String(file.id)))
                    .map((file) => (
                      <option key={file.id} value={file.id}>
                        {file.originalFilename}
                      </option>
                    ))}
                </select>
                <button
                  type="button"
                  className="ghost-button"
                  onClick={addSelectedFile}
                  disabled={!candidateFileId}
                >
                  Add
                </button>
              </div>
            </div>
            {jobFileIds.length > 0 && (
              <ol className="job-file-order">
                {jobFileIds.map((id, index) => {
                  const file = files.find((item) => String(item.id) === id)
                  return (
                    <li key={id}>
                      <span>{file?.originalFilename || `File ${id}`}</span>
                      <div>
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={`Move ${file?.originalFilename || id} up`}
                          disabled={index === 0}
                          onClick={() => moveSelectedFile(index, -1)}
                        >
                          <ArrowUp size={16} />
                        </button>
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={`Move ${file?.originalFilename || id} down`}
                          disabled={index === jobFileIds.length - 1}
                          onClick={() => moveSelectedFile(index, 1)}
                        >
                          <ArrowDown size={16} />
                        </button>
                        <button
                          type="button"
                          className="icon-button danger-button"
                          aria-label={`Remove ${file?.originalFilename || id}`}
                          onClick={() => removeSelectedFile(id)}
                        >
                          <X size={16} />
                        </button>
                      </div>
                    </li>
                  )
                })}
              </ol>
            )}
            {jobType === 'IMAGE_TO_PDF' && (
              <div className="field">
                <label htmlFor="imageOrientation">Page orientation</label>
                <select
                  id="imageOrientation"
                  value={orientation}
                  onChange={(event) => setOrientation(event.target.value)}
                >
                  <option value="PORTRAIT">Portrait</option>
                  <option value="LANDSCAPE">Landscape</option>
                </select>
                <p className="field-hint">Page size: A4</p>
              </div>
            )}
          </>
        ) : (
          <div className="field">
            <label htmlFor="jobFileId">Input file</label>
            <select
              id="jobFileId"
              value={jobFileId}
              onChange={(event) => setJobFileId(event.target.value)}
            >
              <option value="">Select a private-cloud file</option>
              {eligibleFiles.map((file) => (
                <option key={file.id} value={file.id}>
                  {file.originalFilename}
                </option>
              ))}
            </select>
          </div>
        )}

        <button type="submit" className="primary-button" disabled={submittingJob}>
          <Cpu size={16} />
          {submittingJob ? 'Submitting…' : 'Submit job'}
        </button>
      </form>

      {jobsLoading ? (
        <p className="file-state">Loading jobs…</p>
      ) : jobs.length === 0 ? (
        <p className="file-state">No jobs yet.</p>
      ) : (
        <div className="admin-table-wrapper">
          <table className="admin-table">
            <thead>
              <tr>
                <th>ID</th><th>Type</th><th>Priority</th><th>Status</th>
                <th>Submitted</th><th>Result</th><th></th>
              </tr>
            </thead>
            <tbody>
              {jobs.map((job) => (
                <tr key={job.id}>
                  <td>{job.id}</td>
                  <td>{job.jobType}</td>
                  <td>{job.priority}</td>
                  <td>
                    <span className={`job-status is-${String(job.status || '').toLowerCase()}`}>
                      {job.status}
                    </span>
                  </td>
                  <td>{job.submittedAt ? new Date(job.submittedAt).toLocaleString() : '—'}</td>
                  <td>{renderResult(job)}</td>
                  <td>
                    {job.status === 'QUEUED' && (
                      <button
                        type="button"
                        className="ghost-button"
                        disabled={busyJobId === job.id}
                        onClick={() => handleCancelJob(job)}
                      >
                        Cancel
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}
