import Markdown from 'react-markdown'
import remarkBreaks from 'remark-breaks'
import remarkGfm from 'remark-gfm'
import { cloneElement, useId, type ReactElement, type ReactNode } from 'react'

export function Loading({ what = 'Loading' }: { what?: string }) {
  return <p className="muted">{what}…</p>
}

export function ErrorBox({ error }: { error: unknown }) {
  if (!error) {
    return null
  }
  return (
    <p role="alert" className="error">
      {error instanceof Error ? error.message : String(error)}
    </p>
  )
}

/**
 * What the user wrote, as GitHub renders it: GitHub Flavored Markdown, with line breaks kept. Raw
 * HTML isn't rendered, and links only go to http(s) and mailto (react-markdown's defaults).
 */
export function Text({ children }: { children: string | null | undefined }) {
  return children ? (
    <div className="text">
      <Markdown remarkPlugins={[remarkGfm, remarkBreaks]}>{children}</Markdown>
    </div>
  ) : (
    <p className="muted">No description.</p>
  )
}

export function When({ at }: { at: string }) {
  const date = new Date(at)
  return <time dateTime={at} title={date.toLocaleString()}>{date.toLocaleDateString()}</time>
}

export function State({ state, merged }: { state: string; merged?: boolean }) {
  const shown = merged ? 'merged' : state
  return <span className={`state state-${shown}`}>{shown}</span>
}

/** A labelled control. The label names it by id, so the control's value isn't in its name. */
export function Field({ label, children }: { label: string; children: ReactElement<{ id?: string }> }) {
  const id = useId()
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      {cloneElement(children, { id })}
    </div>
  )
}

export function Empty({ children }: { children: ReactNode }) {
  return <p className="muted empty">{children}</p>
}
