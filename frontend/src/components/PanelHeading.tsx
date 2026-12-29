import type { ReactNode } from 'react'

interface PanelHeadingProps {
  id: string
  index: string
  title: string
  meta?: string
  children?: ReactNode
}

export function PanelHeading({ id, index, title, meta, children }: PanelHeadingProps) {
  return (
    <header className="panel__head">
      <span className="panel__index" aria-hidden="true">
        {index}
      </span>
      <div className="panel__heading">
        <h2 className="panel__title" id={id}>
          {title}
        </h2>
        {meta ? <p className="panel__meta">{meta}</p> : null}
      </div>
      {children ? <div className="panel__actions">{children}</div> : null}
    </header>
  )
}
