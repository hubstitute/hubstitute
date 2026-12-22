import Markdown from 'react-markdown'
import remarkBreaks from 'remark-breaks'
import remarkGfm from 'remark-gfm'
import { cloneElement, useId, type ComponentProps, type ReactElement, type ReactNode } from 'react'
import { Link } from 'react-router'
import { useConfig } from './config'
import { useGet } from './hooks'
import { uiLink } from './links'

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
 * HTML isn't rendered, and links only go to http(s) and mailto (react-markdown's defaults). Links
 * to hubstitute, and to github.com for what hubstitute has, open the UI's pages.
 */
export function Text({ children }: { children: string | null | undefined }) {
  return children ? (
    <div className="text">
      <Markdown remarkPlugins={[remarkGfm, remarkBreaks]} components={{ a: MarkdownLink }}>
        {children}
      </Markdown>
    </div>
  ) : (
    <p className="muted">No description.</p>
  )
}

/**
 * A link in Markdown: to the UI's page for it, if there is one (the text stays as written, the
 * original URL is its title). A github.com link stays one until hubstitute is known to have the
 * repository or organisation.
 */
function MarkdownLink({ href, children, node: _node, ...rest }: ComponentProps<'a'> & { node?: unknown }) {
  const target = uiLink(href, useConfig())
  const check = useGet<unknown>(target?.check ?? null)
  if (target && (target.check === null || check.isSuccess)) {
    return (
      <Link to={target.to} title={href} {...rest}>
        {children}
      </Link>
    )
  }
  return (
    <a href={href} {...rest}>
      {children}
    </a>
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
