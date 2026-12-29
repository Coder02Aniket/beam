package com.anike.beam.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record IceServerConfig(List<String> urls, String username, String credential) {
}
