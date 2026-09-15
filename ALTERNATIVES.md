# Design alternatives

Decisions where a reasonable person could go the other way, written down so the trade-offs are
not lost. The shape of the generated code is meant to be harmonious with grpc-java's async server
(`AsyncService` + `ImplBase` + static `bindService`), grpc-java's blocking client v2
(`BlockingV2Stub` + `BlockingClientCall`), and grpc-kotlin's server (`CoroutineImplBase` +
`io.grpc.kotlin.ServerCalls`). If any of this is ever proposed upstream, the grpc maintainers
make the final call on every one of these; this file exists so that conversation starts from the
full picture.

## Server streaming: two overloads, or one method plus `writeAll`

### What we do (0.4.0)

The generated `BlockingService` interface has two overloads for a server-streaming RPC:

```java
default Iterator<Feature> listFeatures(Rectangle request)
    throws StatusException, InterruptedException {
  throw BlockingServerCalls.unimplementedCall(RouteGuideGrpc.getListFeaturesMethod());
}

default void listFeatures(Rectangle request, BlockingServerCall<?, Feature> call)
    throws StatusException, InterruptedException {
  Iterator<Feature> it = listFeatures(request);
  while (it.hasNext()) {
    call.write(it.next());
  }
}
```

The runtime bridge always invokes the handle form. Override the iterator form and the handle
default drains it; override the handle form and the bridge calls it directly; override neither and
the handle default reaches the iterator default, which throws `UNIMPLEMENTED`.

### Why the iterator form is the one that throws

This is forced, not chosen. The handle form is the bridge's entry point, so for an iterator-only
implementation to work, the handle default must delegate to the iterator form. Draining an
iterator into a handle is trivial (pull, then push). The reverse default, producing an `Iterator`
from a push-style handle override, needs a thread and a queue, so it is not a sensible default.
And "override neither" has to bottom out in exactly one `UNIMPLEMENTED` throw, on the leaf that
the other delegates to. That leaf is the iterator form.

An earlier version of this project could tell which overload you had overridden, by having every
default throw a stack-trace-free sentinel that the bridge caught. That sentinel was removed on
purpose: interface defaults that throw a real `UNIMPLEMENTED` status, like upstream's
`AsyncService`, are simpler and need no runtime type to support them. Without the sentinel, the
delegation direction above is the only one available.

### The alternative: one method per RPC, plus `writeAll` on the handle

Make the handle form the only method, throwing `UNIMPLEMENTED` by default, and move the iterator
convenience onto the handle:

```java
default void listFeatures(Rectangle request, BlockingServerCall<?, Feature> call)
    throws StatusException, InterruptedException {
  throw BlockingServerCalls.unimplementedCall(RouteGuideGrpc.getListFeaturesMethod());
}
```

```java
@Override
public void listFeatures(Rectangle request, BlockingServerCall<?, Feature> call)
    throws StatusException {
  call.writeAll(inRange.iterator());   // or an Iterable overload
}
```

**For it**

- Every RPC shape then has exactly one signature, which is what all three references do. Upstream
  async has one method per RPC, the v2 client has one, grpc-kotlin has one.
- It removes the only overloaded method in the generated interface. Overloads are where "which
  one do I override?" questions come from, and where method references in the generated
  `bindService` have to be resolved against a functional interface's arity.
- The interface becomes uniformly "the bridge calls this, nothing else", with no delegation
  between defaults to explain.

**Against it**

- The pull-style form is genuinely pleasant for the common case: return a list's iterator and you
  are done, with no handle in sight. grpc-kotlin's `Flow<Resp>` return is closer in spirit to
  this form than to a handle, so "harmony with the references" cuts both ways here.
- It is a breaking change for anyone who overrode the iterator form in 0.3.0, which includes the
  README's own example. (0.4.0 already changes the handle form's parameter type from the old
  writer type to `BlockingServerCall<?, Resp>`, so most of that cost is paid either way.)
- `writeAll` is a new method on a public runtime type, and its semantics on a cancelled call
  (stop early and return false, or throw) would need deciding and documenting.

### Where this stands

We kept the two overloads for 0.4.0. The author of this project leans toward the single-method
form on harmony grounds but does not consider the difference large enough to break the pull-style
users again on its own. If the generated shape is ever proposed upstream, expect this to be the
first thing reviewers ask about, and expect the answer to depend on whether they weigh "one
method per RPC" or "the simplest possible override for the simplest case" more heavily.
