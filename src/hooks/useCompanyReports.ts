import { useCallback, useEffect, useRef, useState } from 'react'
import type { CompanyReport } from '../utils/companyReports'
import { proxyFetch } from '../utils/proxyFetch'

export interface NewsEntry {
  checkedAt: string | null
  error: { code: string; at: string } | null
  items: { url: string; title: string; date: string }[]
}
export interface ReportsAnswer {
  checkedAt: string | null
  running: boolean
  companies: Record<string, CompanyReport>
  news: Record<string, NewsEntry>
  newsSources: Record<string, string>
}

const POLL_MS = 3_000

/** Mounted only with the Reports view, so nothing is asked or polled while Positions is shown. */
export function useCompanyReports() {
  const [answer, setAnswer] = useState<ReportsAnswer | null>(null)
  const [status, setStatus] = useState<'loading' | 'ready' | 'unreachable'>('loading')

  // Answers can arrive out of order; only the newest request may set state.
  const newest = useRef(0)

  const load = useCallback(async () => {
    const id = ++newest.current
    try {
      const res = await proxyFetch('/api/reports')
      const body = res.ok ? await res.json() : null
      if (!body?.companies) throw new Error('no reports')
      if (id !== newest.current) return
      setAnswer(body)
      setStatus('ready')
    } catch {
      if (id === newest.current) setStatus('unreachable')
    }
  }, [])

  useEffect(() => { load() }, [load])

  const running = answer?.running ?? false
  useEffect(() => {
    if (!running) return
    // The next poll waits for this one, or a server slower than the interval would never be newest.
    let stopped = false
    let timer: ReturnType<typeof setTimeout>
    const poll = () => {
      timer = setTimeout(() => load().then(() => { if (!stopped) poll() }), POLL_MS)
    }
    poll()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [running, load])

  const refresh = useCallback(async () => {
    try {
      const res = await proxyFetch('/api/reports/refresh', { method: 'POST' })
      if (!res.ok) throw new Error('refused')
    } catch {
      setStatus('unreachable')
      return
    }
    await load()
  }, [load])

  /** Null when saved, else the reason. */
  const saveNewsSource = useCallback(async (ticker: string, address: string): Promise<string | null> => {
    try {
      const res = await proxyFetch('/api/reports/news-source', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ticker, address }),
      })
      if (!res.ok) {
        const body = await res.json().catch(() => null)
        return body?.error ?? `The server answered ${res.status}.`
      }
    } catch {
      return 'Could not reach the server.'
    }
    await load()
    return null
  }, [load])

  return { answer, status, refresh, saveNewsSource }
}
