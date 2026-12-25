import axios from 'axios'
import { parseFinancial, serializeFinancial } from '../utils/money.js'

const api = axios.create({
  baseURL: '/api/v1/',
  allowAbsoluteUrls: false,
  adapter: 'fetch',
  fetchOptions: { mode: 'same-origin', redirect: 'error', cache: 'no-store' },
  withCredentials: false,
  timeout: 10000,
  responseType: 'text',
  transformResponse: [text => text],
  transformRequest: [body => body === undefined ? undefined : serializeFinancial(body)],
})

const messages = {
  400: 'The request was invalid.',
  401: 'The key is invalid or revoked. Enter a valid development key.',
  403: 'Access was denied.',
  404: 'The requested resource was not found.',
  409: 'The request conflicts with the current state.',
  429: 'Request limit reached.',
  500: 'The backend could not complete the request.',
  502: 'Cannot reach the API. Check the connection and backend.',
  503: 'A required service is unavailable. Try again later.',
}

function validRow(row, resource) {
  if (typeof row?.id !== 'string' || typeof row.currency !== 'string' || !/^[A-Z]{3}$/.test(row.currency)) return false
  if (resource === 'wallets') return typeof row.balance === 'string'
  return typeof row.amount === 'string' && typeof row.refundedAmount === 'string' &&
    ['SUCCESS', 'FAILED', 'PENDING', 'PROCESSING'].includes(row.status) &&
    typeof row.createdAt === 'string' && Number.isFinite(Date.parse(row.createdAt))
}

async function list(resource, key, signal) {
  let response
  try {
    response = await api.get(resource, {
      signal, params: { page: 0, size: 20 }, headers: { 'X-API-Key': key },
    })
  } catch (error) {
    const status = error.response?.status
    const seconds = Number(error.response?.headers['retry-after'])
    const wait = status === 429 ? (Number.isSafeInteger(seconds) && seconds > 0 ? seconds : 60) : 0
    throw Object.assign(new Error(messages[status] || 'Cannot reach the API. Check the connection and backend.'), { status, wait })
  }

  try {
    const page = parseFinancial(response.data)
    if (response.status === 200 && Array.isArray(page.items) &&
        Number.isSafeInteger(page.totalElements) && page.totalElements >= page.items.length &&
        page.items.every(row => validRow(row, resource))) {
      return page
    }
  } catch {
    // Never forward response text or parser diagnostics to the UI.
  }
  throw new Error('The server returned an invalid listing. Please try again.')
}

export const wallets = (key, signal) => list('wallets', key, signal)
export const payments = (key, signal) => list('payments', key, signal)
