
import axios from 'axios'

const TOKEN_KEY = 'minicloud.token'

const client = axios.create({
  baseURL: '/api',
  headers: {
    'Content-Type': 'application/json',
  },
})

client.interceptors.request.use((config) => {
  const token = localStorage.getItem(TOKEN_KEY)

  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }

  return config
})

client.interceptors.response.use(
  (response) => response,
  (error) => {
    const url = error.config?.url ?? ''
    const isPublicAuthRequest = /\/auth\/(login|register)$/.test(url)

    if (
      error.response?.status === 401 &&
      !isPublicAuthRequest &&
      localStorage.getItem(TOKEN_KEY)
    ) {
      window.dispatchEvent(new Event('minicloud:session-expired'))
    }

    return Promise.reject(error)
  },
)

export default client
