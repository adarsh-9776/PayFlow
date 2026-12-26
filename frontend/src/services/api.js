import axios from 'axios'
import { parseFinancial, serializeFinancial, units } from '../utils/money.js'
import { source } from '../utils/operation.js'

const api = axios.create({
  baseURL: '/api/v1/',
  allowAbsoluteUrls: false,
  adapter: 'fetch',
  fetchOptions: { mode: 'same-origin', redirect: 'error', cache: 'no-store' },
  withCredentials: 'same-origin',
  timeout: 10000,
  responseType: 'text',
  transformResponse: [text => text],
  transformRequest: [body => body === undefined ? undefined : serializeFinancial(body)],
})

const messages = {
  400: 'The request was invalid.',
  401: 'Your session has expired or was revoked. Sign in again.',
  403: 'Access was denied.',
  404: 'The requested resource was not found.',
  409: 'The request conflicts with the current state.',
  429: 'Request limit reached.',
  500: 'The backend could not complete the request.',
  502: 'Cannot reach the API. Check the connection and backend.',
  503: 'A required service is unavailable. Try again later.',
}

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

const parents = { refunds: 'payments', transfers: 'wallets', transactions: 'wallets' }

export function requestFailure(response) {
  const status = response?.status
  const seconds = Number(response?.headers?.['retry-after'])
  const wait = status === 429 ? (Number.isSafeInteger(seconds) && seconds > 0 ? seconds : 60) : 0
  const message = messages[status] || 'Cannot reach the API. Check the connection and backend.'
  return Object.assign(new Error(message), { status, wait })
}

function validRow(row, resource, parentId) {
  if (!uuid.test(row?.id) || typeof row.createdAt !== 'string' || !Number.isFinite(Date.parse(row.createdAt))) return false
  if (resource === 'transactions') {
    return row.walletId === parentId && source(row) !== null &&
      typeof row.amount === 'string' && typeof row.resultingBalance === 'string' &&
      [row.paymentId, row.refundId, row.transferId].every(value => value == null || uuid.test(value))
  }
  if (typeof row.currency !== 'string' || !/^[A-Z]{3}$/.test(row.currency)) return false
  if (resource !== 'wallets' && typeof row.amount !== 'string') return false
  if (resource === 'refunds') return row.paymentId === parentId && (row.reason == null || typeof row.reason === 'string')
  if (resource === 'transfers') {
    return uuid.test(row.senderWalletId) && uuid.test(row.receiverWalletId) &&
      [row.senderWalletId, row.receiverWalletId].includes(parentId)
  }
  if (!Number.isFinite(Date.parse(row.updatedAt))) return false
  if (resource === 'wallets') return typeof row.balance === 'string'
  return typeof row.remainingRefundableAmount === 'string' && typeof row.refundedAmount === 'string' &&
    ['SUCCESS', 'FAILED', 'PENDING', 'PROCESSING'].includes(row.status) &&
    ['NOT_REFUNDED', 'PARTIALLY_REFUNDED', 'FULLY_REFUNDED'].includes(row.refundStatus)
}

// Only these fixed same-origin routes can receive login data.
export async function browserSession(action, csrf, credentials, signal) {
  if (!['session', 'login', 'logout'].includes(action)) throw new Error('Invalid session action.')
  try {
    const response = await api.request({
      url: 'auth/' + action, method: action === 'session' ? 'GET' : 'POST',
      data: credentials, signal,
      headers: action === 'session' ? {} : { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf },
    })
    if (action !== 'session') return
    const state = JSON.parse(response.data)
    if (typeof state.authenticated !== 'boolean' || !state.csrfToken) throw new Error()
    return state
  } catch (error) {
    const failure = requestFailure(error.response)
    if (action === 'login' && failure.status === 401) failure.message = 'Invalid username or password.'
    throw failure
  }
}

export async function request(csrf, signal, options) {
  const { resource, id, entryId, action, body, token, page = 0, status } = options
  const nested = Object.hasOwn(parents, resource)
  const write = Boolean(action || body)
  if ((!nested && !['payments', 'wallets'].includes(resource)) ||
      ((id || nested) && !uuid.test(id)) ||
      (entryId && (!nested || !uuid.test(entryId) || resource === 'transactions')) ||
      (action && (nested || !id || !['credit', 'debit', 'process'].includes(action))) ||
      (write && (entryId || resource === 'transactions'))) {
    throw new Error('Invalid resource.')
  }
  const path = nested ? [parents[resource], id, resource, entryId] : [resource, id, action]
  const detailId = nested ? entryId : id
  const headers = { 'X-CSRF-TOKEN': csrf }
  if (body) headers['Content-Type'] = 'application/json'
  if (token) headers['Idempotency-Key'] = token
  let response
  try {
    response = await api.request({
      url: path.filter(Boolean).join('/'), method: write ? 'POST' : 'GET', data: body, headers, signal,
      params: write || detailId ? undefined : { page, size: 20, status: status || undefined },
    })
  } catch (error) {
    throw requestFailure(error.response)
  }

  try {
    const result = parseFinancial(response.data)
    if (action === 'credit' || action === 'debit') {
      if (response.status === 200 && result.walletId === id && result.type === action.toUpperCase() &&
          typeof result.resultingBalance === 'string') return result
    } else if (write || detailId) {
      if (write && nested) {
        if (result.currency !== options.currency || units(result.amount) !== units(body.amount)) throw new Error()
        if (resource === 'transfers' && (result.senderWalletId !== id || result.receiverWalletId !== body.receiverWalletId)) throw new Error()
      }
      const validStatus = action !== 'process' || ['SUCCESS', 'FAILED'].includes(result.status)
      if (validStatus && [200, 201].includes(response.status) && validRow(result, resource, id) && (!detailId || result.id === detailId)) {
        return { ...result, created: response.status === 201 }
      }
    } else if (response.status === 200 && Array.isArray(result.items) && result.page === page && result.size === 20 &&
        Number.isSafeInteger(result.totalElements) && result.totalElements >= result.items.length &&
        result.items.every(row => validRow(row, resource, id))) {
      return result
    }
  } catch {
    // Keep response data and parser details out of errors.
  }
  throw new Error('The server returned an invalid response.')
}
