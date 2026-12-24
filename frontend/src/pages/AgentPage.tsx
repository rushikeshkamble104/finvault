import { useState } from 'react';
import { Bot, Send } from 'lucide-react';
import { api } from '../api/client';

interface Message {
  role: 'user' | 'assistant';
  content: string;
  meta?: string;
}

const SUGGESTIONS = [
  'Summarize my current net worth and asset allocation.',
  'What is my current credit card utilization?',
  'Which asset class holds the largest share of my portfolio?',
];

export function AgentPage() {
  const [messages, setMessages] = useState<Message[]>([]);
  const [input, setInput] = useState('');
  const [loading, setLoading] = useState(false);

  const sendQuestion = async (question: string) => {
    const trimmed = question.trim();
    if (!trimmed || loading) return;

    setMessages((prev) => [...prev, { role: 'user', content: trimmed }]);
    setInput('');
    setLoading(true);
    try {
      const res = await api.askAgent(trimmed);
      setMessages((prev) => [
        ...prev,
        {
          role: 'assistant',
          content: res.answer,
          meta: res.grounded ? 'From your data' : 'Offline',
        },
      ]);
    } catch (err) {
      setMessages((prev) => [
        ...prev,
        {
          role: 'assistant',
          content: err instanceof Error ? err.message : 'Unable to reach backend',
          meta: 'Error',
        },
      ]);
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="flex h-[calc(100vh-9rem)] flex-col space-y-4">
      <h1 className="text-[26px] font-semibold tracking-tight text-[var(--fv-ink)]">Finance Agent</h1>

      <div className="flex flex-wrap gap-2">
        {SUGGESTIONS.map((s) => (
          <button
            key={s}
            onClick={() => sendQuestion(s)}
            className="fv-subcard px-3 py-1.5 text-[12px] text-[var(--fv-ink-secondary)] transition-colors hover:border-[var(--fv-accent)] hover:text-[var(--fv-accent)]"
          >
            {s}
          </button>
        ))}
      </div>

      <div className="fv-card flex-1 space-y-3 overflow-y-auto p-4">
        {messages.length === 0 ? (
          <div className="flex h-full flex-col items-center justify-center text-center text-[var(--fv-ink-muted)]">
            <Bot className="mb-2 h-8 w-8 text-[var(--fv-accent)]" />
            <p className="text-[13.5px]">Ask a question about your portfolio, holdings, or trends.</p>
          </div>
        ) : (
          messages.map((m, idx) => (
            <div key={idx} className={`flex ${m.role === 'user' ? 'justify-end' : 'justify-start'}`}>
              <div
                style={
                  m.role === 'user'
                    ? { backgroundColor: 'var(--fv-accent)', color: '#FAF9F6' }
                    : { backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink)' }
                }
                className="max-w-2xl whitespace-pre-wrap rounded-xl px-4 py-2.5 text-[13.5px]"
              >
                <div>{m.content}</div>
                {m.meta && <div className="mt-1.5 text-[10.5px] opacity-65">{m.meta}</div>}
              </div>
            </div>
          ))
        )}
      </div>

      <form
        onSubmit={(e) => {
          e.preventDefault();
          sendQuestion(input);
        }}
        className="flex gap-2"
      >
        <input
          value={input}
          onChange={(e) => setInput(e.target.value)}
          placeholder="Ask your finance agent..."
          className="fv-input flex-1 px-4 py-2.5 text-[13.5px]"
        />
        <button type="submit" disabled={loading} className="fv-btn-primary inline-flex items-center gap-2 px-5 py-2.5 text-[13px]">
          <Send className="h-4 w-4" />
          {loading ? 'Thinking...' : 'Ask'}
        </button>
      </form>
    </div>
  );
}
