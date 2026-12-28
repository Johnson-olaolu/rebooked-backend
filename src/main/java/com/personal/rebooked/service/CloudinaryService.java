package com.personal.rebooked.service;

import com.cloudinary.Cloudinary;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

@RequiredArgsConstructor
@Service
public class CloudinaryService {

    private final Cloudinary cloudinary;

    @Value("${cloudinary.folder-name}")
    private String folderName;

    public Map<String, Object> upload (MultipartFile file){
        return upload(file, false);
    }

    /** resize: store at most 1600 px on the long side as a JPEG (assistant photos, §25f). */
    public Map<String, Object> upload(MultipartFile file, boolean resize) {
       try {
           Map<String, Object> options = new HashMap<>();
           options.put("folder", folderName);
           if (resize) {
               options.put("transformation", new com.cloudinary.Transformation<>()
                       .width(1600).height(1600).crop("limit").quality("auto:good"));
               options.put("format", "jpg");
           }
           return cloudinary.uploader().upload(file.getBytes(), options );
       } catch (Exception e) {
           throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
       }
    }

    public  boolean delete (String cloudinaryPublicId){
        // Files that point at an external URL (e.g. the demo seeder's Open Library covers) have nothing in Cloudinary
        if (cloudinaryPublicId == null || cloudinaryPublicId.isBlank()) return true;
        try {
            Map result = cloudinary.uploader().destroy(cloudinaryPublicId, new HashMap());
            return "ok".equals(result.get("result"));
        }catch (Exception e){
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }

    }
}
