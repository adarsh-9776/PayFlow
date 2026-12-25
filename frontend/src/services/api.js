import axios from 'axios'

// Preserve decimal tokens until a lossless parser and serializer are integrated.
export const api = axios.create({
  baseURL: '/api/v1/',
  allowAbsoluteUrls: false,
  timeout: 10000,
  responseType: 'text',
  transformResponse: [(text) => text],
  transformRequest: [(body) => {
    if (body !== undefined && typeof body !== 'string') {
      throw new TypeError('Expected losslessly serialized JSON text.')
    }
    return body
  }],
})

api.interceptors.response.use(undefined, (error) => {
  // Never pass the Axios request, headers or body to the UI.
  return Promise.reject({ status: error.response?.status ?? 0, message: 'Request failed.' })
})
