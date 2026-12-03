import { useRef, useState, type DragEvent, type ReactNode } from 'react'
import { useStore } from '../store'
import { Icon, Modal } from '../ui'

const CONSOLE = 'https://console.cloud.google.com'
const SCOPE = 'https://www.googleapis.com/auth/drive.file'

/** A value the person has to type into Google's page, with a one-click copy. */
function Copy({ label, value }: { label: string; value: string }): ReactNode {
  const [done, setDone] = useState(false)
  return (
    <div className="gs-copy">
      <span className="gs-copy-label">{label}</span>
      <code>{value}</code>
      <button
        className="btn"
        onClick={() => {
          void navigator.clipboard
            .writeText(value)
            .then(() => {
              setDone(true)
              setTimeout(() => setDone(false), 1500)
            })
            .catch(() => undefined)
        }}
      >
        {done ? 'Copied' : 'Copy'}
      </button>
    </div>
  )
}

function Open({ href, children }: { href: string; children: ReactNode }): ReactNode {
  return (
    <a className="btn primary gs-open" href={href} target="_blank" rel="noreferrer">
      {children}
    </a>
  )
}

/**
 * Walks a first-time person through creating their own Google sign-in client. Google offers
 * no way to create one automatically, so each step opens the right page and gives the exact
 * values to type; the last step takes the downloaded file.
 */
export function GoogleSetup({
  onClose,
  onDone
}: {
  onClose: () => void
  onDone: () => void
}): ReactNode {
  const { api, toast } = useStore()
  const [step, setStep] = useState(0)
  const [company, setCompany] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [over, setOver] = useState(false)
  const picker = useRef<HTMLInputElement>(null)

  const upload = async (file: File | undefined): Promise<void> => {
    if (!file || !api) return
    setBusy(true)
    setError(null)
    try {
      await api.uploadClient(file)
      toast('Google sign-in is set up. Now connect your accounts.')
      onDone()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'That file was rejected.')
    } finally {
      setBusy(false)
    }
  }

  const onDrop = (e: DragEvent): void => {
    e.preventDefault()
    setOver(false)
    void upload(e.dataTransfer.files?.[0])
  }

  const steps: { title: string; body: ReactNode }[] = [
    {
      title: 'Create a project',
      body: (
        <>
          <p>
            Google needs a place to register UniDrive. It is free and takes a minute. Sign in with
            the Google account you want to own the setup.
          </p>
          <Open href={`${CONSOLE}/projectcreate`}>Open “New project”</Open>
          <Copy label="Project name" value="UniDrive" />
          <p className="gs-hint">Click <b>Create</b>, then wait for the project to be selected.</p>
        </>
      )
    },
    {
      title: 'Turn on the Drive API',
      body: (
        <>
          <p>This lets UniDrive store files in your Google Drive.</p>
          <Open href={`${CONSOLE}/apis/library/drive.googleapis.com`}>Open “Google Drive API”</Open>
          <p className="gs-hint">
            Check that your <b>UniDrive</b> project is selected at the top, then click{' '}
            <b>Enable</b>. Wait 2–3 minutes for it to take effect.
          </p>
        </>
      )
    },
    {
      title: 'Set up the consent screen',
      body: (
        <>
          <p>This is the screen Google shows when you sign in.</p>
          <label className="gs-check">
            <input
              type="checkbox"
              checked={company}
              onChange={(e) => setCompany(e.target.checked)}
            />
            This is a company Google Workspace account
          </label>
          <Open href={`${CONSOLE}/auth/overview`}>Open “Google Auth Platform”</Open>
          <p className="gs-hint">Click <b>Get started</b> and fill in:</p>
          <Copy label="App name" value="UniDrive" />
          <p className="gs-hint">
            <b>User support email</b> and <b>Contact email</b>: your own address. <b>Audience</b>:{' '}
            {company ? (
              <>
                choose <b>Internal</b>. Only people in your company can sign in, with no test-user
                list and no 7-day expiry.
              </>
            ) : (
              <>
                choose <b>External</b>.
              </>
            )}
          </p>
          <p className="gs-hint">
            Then open <b>Data Access → Add or remove scopes</b> and add:
          </p>
          <Copy label="Scope" value={SCOPE} />
          {!company && (
            <p className="gs-hint">
              Under <b>Audience → Test users</b>, add <b>every Gmail address</b> you will connect to
              UniDrive, including your own.
            </p>
          )}
        </>
      )
    },
    {
      title: 'Create the sign-in client',
      body: (
        <>
          <p>This is the one UniDrive uses to sign in to your accounts.</p>
          <Open href={`${CONSOLE}/auth/clients/create`}>Open “Create OAuth client”</Open>
          <p className="gs-hint">
            Set <b>Application type</b> to <b>Desktop app</b> (not Web application), name it{' '}
            <b>UniDrive</b>, click <b>Create</b>, then click <b>Download JSON</b>.
          </p>
        </>
      )
    },
    {
      title: 'Give the file to UniDrive',
      body: (
        <>
          <p>Drop the downloaded file here. UniDrive checks it and keeps it private to you.</p>
          <input
            ref={picker}
            type="file"
            accept=".json,application/json"
            hidden
            onChange={(e) => {
              const f = e.target.files?.[0]
              e.target.value = ''
              void upload(f)
            }}
          />
          <div
            className={`gs-drop${over ? ' over' : ''}`}
            onDragOver={(e) => {
              e.preventDefault()
              setOver(true)
            }}
            onDragLeave={() => setOver(false)}
            onDrop={onDrop}
            onClick={() => picker.current?.click()}
            role="button"
            tabIndex={0}
            onKeyDown={(e) => e.key === 'Enter' && picker.current?.click()}
          >
            {busy ? 'Checking…' : 'Drop client_secret….json here, or click to choose'}
          </div>
          {error && <p className="gs-error">{error}</p>}
          <p className="gs-hint">
            Later, to stop sign-ins expiring every 7 days, open <b>Audience</b> in Google Auth
            Platform and click <b>Publish app</b>.
          </p>
        </>
      )
    }
  ]

  const last = step === steps.length - 1
  return (
    <Modal
      title={`Set up Google sign-in · step ${step + 1} of ${steps.length}`}
      onClose={onClose}
      width={520}
      footer={
        <>
          <button className="btn" disabled={step === 0} onClick={() => setStep(step - 1)}>
            Back
          </button>
          {!last && (
            <button className="btn primary" onClick={() => setStep(step + 1)}>
              Done, next <Icon name="check" size={13} />
            </button>
          )}
        </>
      }
    >
      <div className="gs-dots" aria-hidden>
        {steps.map((_, i) => (
          <span key={i} className={i === step ? 'on' : i < step ? 'done' : ''} />
        ))}
      </div>
      <h3 className="gs-title">{steps[step].title}</h3>
      {steps[step].body}
    </Modal>
  )
}
