import { Component, ErrorInfo, ReactNode } from 'react';

interface ErrorBoundaryProps {
  children: ReactNode;
  scope?: string;
}

interface ErrorBoundaryState {
  hasError: boolean;
  errorMessage: string;
}

export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  public state: ErrorBoundaryState = {
    hasError: false,
    errorMessage: '',
  };

  public static getDerivedStateFromError(error: Error): ErrorBoundaryState {
    return {
      hasError: true,
      errorMessage: error?.message || 'Unexpected rendering error.',
    };
  }

  public componentDidCatch(error: Error, info: ErrorInfo): void {
    console.error(`[ErrorBoundary:${this.props.scope || 'app'}]`, error, info.componentStack);
  }

  private handleReset = () => {
    this.setState({ hasError: false, errorMessage: '' });
  };

  public render(): ReactNode {
    if (!this.state.hasError) {
      return this.props.children;
    }

    return (
      <div
        role="alert"
        style={{
          margin: '24px auto',
          maxWidth: 640,
          padding: 24,
          borderRadius: 16,
          border: '1px solid rgba(244, 63, 94, 0.4)',
          background: 'rgba(28, 12, 18, 0.96)',
          color: '#fce7f3',
          fontFamily: 'system-ui, -apple-system, sans-serif',
        }}
      >
        <h2 style={{ margin: '0 0 8px', fontSize: 18, fontWeight: 700 }}>
          {this.props.scope ? `${this.props.scope} ran into an error` : 'FinVault ran into an error'}
        </h2>
        <p style={{ margin: '0 0 16px', fontSize: 13, opacity: 0.88, lineHeight: 1.5 }}>
          {this.state.errorMessage}
        </p>
        <div style={{ display: 'flex', gap: 10 }}>
          <button
            type="button"
            onClick={this.handleReset}
            style={{
              padding: '8px 14px',
              borderRadius: 10,
              border: '1px solid rgba(216, 178, 104, 0.5)',
              background: 'rgba(216, 178, 104, 0.16)',
              color: '#f5d996',
              fontSize: 13,
              fontWeight: 600,
              cursor: 'pointer',
            }}
          >
            Try again
          </button>
          <button
            type="button"
            onClick={() => window.location.reload()}
            style={{
              padding: '8px 14px',
              borderRadius: 10,
              border: '1px solid rgba(255, 255, 255, 0.18)',
              background: 'transparent',
              color: '#fff',
              fontSize: 13,
              fontWeight: 600,
              cursor: 'pointer',
            }}
          >
            Reload window
          </button>
        </div>
      </div>
    );
  }
}
