import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useApi, type RequestOptions } from './api'

/** A GET of the API, cached by its path. */
export function useGet<T>(
  path: string | null,
  options: { text?: boolean; refetchInterval?: (data: T | undefined) => number | false } = {},
) {
  const api = useApi()
  return useQuery({
    queryKey: [path, options.text ?? false],
    queryFn: () => api<T>(path!, { text: options.text }),
    enabled: path !== null,
    refetchInterval: options.refetchInterval
      ? (query) => options.refetchInterval!(query.state.data as T | undefined)
      : undefined,
  })
}

/**
 * A change through the API. Afterwards, every cached GET whose path starts with one of
 * {@code invalidates} is fetched again.
 */
export function useChange<T, V = void>(
  request: (variables: V) => { path: string } & RequestOptions,
  invalidates: string[],
  onSuccess?: (result: T, variables: V) => void,
) {
  const api = useApi()
  const queries = useQueryClient()
  return useMutation({
    mutationFn: (variables: V) => {
      const { path, ...options } = request(variables)
      return api<T>(path, options)
    },
    onSuccess: async (result, variables) => {
      await queries.invalidateQueries({
        predicate: (query) =>
          typeof query.queryKey[0] === 'string' &&
          invalidates.some((prefix) => (query.queryKey[0] as string).startsWith(prefix)),
      })
      onSuccess?.(result, variables)
    },
  })
}
