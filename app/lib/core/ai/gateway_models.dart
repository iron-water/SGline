import 'dart:convert';

import 'package:http/http.dart' as http;

import 'ai_endpoint.dart';

class GatewayModel {
  const GatewayModel({required this.id, this.name});

  final String id;
  final String? name;

  String get label => name?.trim().isNotEmpty == true ? name! : id;
}

class GatewayModels {
  const GatewayModels._();

  static Future<List<GatewayModel>> fetch({
    required String baseUrl,
    String apiKey = '',
    Duration timeout = const Duration(seconds: 5),
  }) async {
    final endpoint = modelsEndpoint(baseUrl);
    final http.Response response;
    try {
      response = await http
          .get(
            Uri.parse(endpoint),
            headers: {
              'Accept': 'application/json',
              if (apiKey.trim().isNotEmpty)
                'Authorization': 'Bearer ${apiKey.trim()}',
            },
          )
          .timeout(timeout);
    } on Exception catch (error) {
      throw GatewayException('Could not reach the Magpie gateway: $error');
    }
    if (response.statusCode != 200) {
      throw GatewayException(
        AiEndpoint.describeError(response.statusCode, response.body),
      );
    }

    try {
      final decoded = jsonDecode(response.body);
      if (decoded is! Map || decoded['data'] is! List) {
        throw const FormatException();
      }
      final models = [
        for (final item in decoded['data'] as List)
          if (item is Map && item['id'] is String)
            GatewayModel(
              id: item['id'] as String,
              name: item['name'] as String?,
            ),
      ];
      if (models.isEmpty) {
        throw const FormatException();
      }
      return models;
    } on FormatException {
      throw GatewayException('Magpie returned an invalid /models response.');
    } on TypeError {
      throw GatewayException('Magpie returned an invalid /models response.');
    }
  }

  static String modelsEndpoint(String baseUrl) {
    final trimmed = baseUrl.trim();
    final uri = Uri.tryParse(trimmed);
    if (uri == null || !uri.hasScheme || !uri.hasAuthority) {
      throw GatewayException('Invalid Magpie gateway URL: $trimmed');
    }
    if (uri.scheme != 'http' && uri.scheme != 'https') {
      throw GatewayException('Magpie gateway must use http or https.');
    }

    final path = uri.path.replaceAll(RegExp(r'/+$'), '');
    final versioned = path.toLowerCase().endsWith('/v1') ? path : '$path/v1';
    return uri.replace(path: '$versioned/models').toString();
  }
}

class GatewayException implements Exception {
  GatewayException(this.message);

  final String message;

  @override
  String toString() => message;
}
