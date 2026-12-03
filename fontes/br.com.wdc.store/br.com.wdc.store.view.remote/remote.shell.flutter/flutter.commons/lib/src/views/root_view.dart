import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../generated/messages.dart' show MessageKeys;
import '../i18n.dart';
import '../widgets/error_banner.dart';
import 'package:remote_bridge_flutter/remote_bridge_flutter.dart';

/// RootView — shows the content view pushed by the server, and each unexpected
/// error as a toast over it.
class RootView extends BaseView {
  const RootView({super.key, required super.vsid});

  static const viewId = 'f2d345c4a610';

  @override
  State<RootView> createState() => _RootViewState();
}

class _RootViewState extends BaseViewState<RootView> {
  /// How long a toast stays.
  static const _toastDuration = Duration(seconds: 8);

  /// The count of the last unexpected error shown: a toast goes out only for a new one.
  int _shownErrorSeq = 0;
  String? _toast;
  Timer? _toastTimer;

  @override
  void dispose() {
    _toastTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final contentViewId = scope['contentViewId'] as String?;

    // An unexpected error: a toast over the content, once per error (the count tells a new one). The action that
    // failed changed nothing, so the content stays on the screen
    final errorSeq = (scope['errorSeq'] as num?)?.toInt() ?? 0;
    if (errorSeq != _shownErrorSeq) {
      _shownErrorSeq = errorSeq;
      final errorMessage = StoreI18n.message(scope['errorMessage']);
      if (errorMessage.isNotEmpty) {
        WidgetsBinding.instance.addPostFrameCallback((_) => _showToast(errorMessage));
      }
    }

    final content = contentViewId != null
        ? slot(contentViewId)
        : Padding(
            padding: const EdgeInsets.all(16),
            child: ErrorBanner(message: StoreI18n.text(MessageKeys.homeMissingContent)),
          );

    return Stack(
      children: [
        Positioned.fill(child: content),
        if (_toast != null)
          Positioned(
            top: 16,
            left: 16,
            right: 16,
            child: Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 560),
                child: ErrorBanner(message: _toast!),
              ),
            ),
          ),
      ],
    );
  }

  void _showToast(String message) {
    if (!mounted) return;
    setState(() => _toast = message);
    _toastTimer?.cancel();
    _toastTimer = Timer(_toastDuration, () {
      if (mounted) setState(() => _toast = null);
    });
  }
}
