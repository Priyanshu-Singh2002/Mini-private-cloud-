
import client from './client'

export function getFiles() {
  return client.get('/files')
}

export function uploadFile(file) {
  const formData = new FormData()
  formData.append('file', file)

  return client.post('/files/upload', formData, {
    headers: {
      'Content-Type': 'multipart/form-data',
    },
  })
}

export function uploadFolder(folderName, files, compressionLevel, onUploadProgress) {
  const formData = new FormData()
  formData.append('folderName', folderName)
  formData.append('compressionLevel', String(compressionLevel))
  files.forEach(({ file, relativePath }) => {
    formData.append('files', file, file.name)
    formData.append('paths', relativePath)
  })

  return client.post('/files/folder', formData, {
    headers: {
      'Content-Type': 'multipart/form-data',
    },
    onUploadProgress,
  })
}

export function downloadFile(fileId) {
  return client.get(`/files/${fileId}/download`, {
    responseType: 'blob',
  })
}

export function getFileContent(fileId) {
  return client.get(`/files/${fileId}/content`, {
    responseType: 'blob',
  })
}

export function saveFileContent(fileId, content, etag) {
  return client.put(`/files/${fileId}/content`, content, {
    headers: {
      'Content-Type': 'application/octet-stream',
      'If-Match': etag,
    },
  })
}

export function saveTextFile(filename, content) {
  return client.post('/files/editor-copy', content, {
    params: { filename },
    headers: {
      'Content-Type': 'application/octet-stream',
    },
  })
}

export function compressFile(fileId, compressionLevel) {
  return client.post(`/files/${fileId}/compress`, null, {
    params: { compressionLevel },
  })
}

export function deleteFile(fileId) {
  return client.delete(`/files/${fileId}`)
}
