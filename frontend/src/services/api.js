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

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

function validRow(row, resource) {
  if (!uuid.test(row?.id) || typeof row.currency !== 'string' || !/^[A-Z]{3}$/.test(row.currency)) return false
  if (![row.createdAt, row.updatedAt].every(time => typeof time === 'string' && Number.isFinite(Date.parse(time)))) return false
  if (resource === 'wallets') return typeof row.balance === 'string'
  return typeof row.amount === 'string' && typeof row.refundedAmount === 'string' &&
    ['SUCCESS', 'FAILED', 'PENDING', 'PROCESSING'].includes(row.status) &&
    ['NOT_REFUNDED', 'PARTIALLY_REFUNDED', 'FULLY_REFUNDED'].includes(row.refundStatus)
}

export async function request(key, signal, { resource, id, action, body, token, page = 0, status }) {
  const path = [resource, id, action].filter(Boolean).join('/')
  if (!['payments', 'wallets'].includes(resource) || (id && !uuid.test(id)) ||
      (action && (!id || !['credit', 'debit', 'process'].includes(action)))) {
    throw new Error('Invalid resource.')
  }
  const write = Boolean(action || body)
  const headers = { 'X-API-Key': key }
  if (body) headers['Content-Type'] = 'application/json'
  if (token) headers['Idempotency-Key'] = token
  let response
  try {
    response = await api.request({
      url: path, method: write ? 'POST' : 'GET', data: body, headers, signal,
      params: write || id ? undefined : { page, size: 20, status: status || undefined },
    })
  } catch (error) {
    const status = error.response?.status
    const seconds = Number(error.response?.headers['retry-after'])
    const wait = status === 429 ? (Number.isSafeInteger(seconds) && seconds > 0 ? seconds : 60) : 0
    throw Object.assign(new Error(messages[status] || 'Cannot reach the API. Check the connection and backend.'), { status, wait })
  }

  try {
    const result = parseFinancial(response.data)
    if (action === 'credit' || action === 'debit') {
      if (response.status === 200 && result.walletId === id && result.type === action.toUpperCase() &&
          typeof result.resultingBalance === 'string') return result
    } else if (write || id) {
      const validStatus = action !== 'process' || ['SUCCESS', 'FAILED'].includes(result.status)
      if (validStatus && [200, 201].includes(response.status) && validRow(result, resource) && (!id || result.id === id)) {
        return { ...result, created: response.status === 201 }
      }
    } else if (response.status === 200 && Array.isArray(result.items) && result.page === page && result.size === 20 &&
        Number.isSafeInteger(result.totalElements) && result.totalElements >= result.items.length &&
        result.items.every(row => validRow(row, resource))) {
      return result
    }
  } catch {
    // Keep response data and parser details out of errors.
  }
  throw new Error('The server returned an invalid response.')
}
